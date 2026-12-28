// Verifies Aura Zen Garden (Blood XR, bxr.abi v1): builds the standalone Blood 0.0.25 package to
// wasm, checks the contract and environment, runs 300+ warm frames with moving head and hands while
// watching WASM memory pages, drives bare-hand pinches and desktop/pointer touches, and exercises
// zen_state, zen_ripple and zen_reset.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-zen.mjs');
const wasmPath = resolve(root, 'dist/aura-zen.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-zen.wasm');

// Mirror the garden constants in zen.blood so tests can aim hands and pointers at it.
const GARDEN_Y = 1.08;
const GARDEN_Z = -1.02;
const SAND_X = -0.25;
const SAND_Z = 0.02;
const POND_X = 0.33;
const POND_Z = 0.03;
const POND_R = 0.23;
const SURFACE_Y = GARDEN_Y + 0.063;
const ATTRACT_LIMIT = POND_R * 0.68;
const TARGET_HZ = 90;
const DT = 1 / TARGET_HZ;

const S = {
  timeMs: 0, targetHz: 1, frames: 2, ripples: 3, spawned: 4, pinches: 5, handMask: 6,
  koi: 7, attracted: 8, attractMs: 9, attractX: 10, attractZ: 11, fireflies: 12,
  embers: 13, resets: 14, blossoms: 15,
};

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

function f32FromBits(bits) {
  const buf = new ArrayBuffer(4);
  new Uint32Array(buf)[0] = bits >>> 0;
  return new Float32Array(buf)[0];
}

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

function writeHead(x, pos, yaw, pitch = 0) {
  const cp = Math.cos(pitch / 2);
  const sp = Math.sin(pitch / 2);
  const sy = Math.sin(yaw / 2);
  const cy = Math.cos(yaw / 2);
  // yaw about Y, then pitch about X.
  const quat = [cy * sp, sy * cp, -sy * sp, cy * cp];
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
  x.input[abi.IN_DT] = DT;
  x.input[abi.IN_TIME] = 0;
  x.input[abi.IN_VIEW_COUNT] = 1;
  x.input[abi.IN_MODE] = mode;
  x.input[abi.IN_DEVICE] = device;
  x.input[abi.IN_REFRESH_HZ] = TARGET_HZ;
  x.input[abi.IN_BLEND] = blend;
  x.input[abi.IN_BEAT] = abi.NO_BEAT;
  writeHead(x, headPos, yaw);
}

/**
 * Poses a hand flat above the garden with 25 joints so `bxr.input.Tracker` sees a real hand centred
 * on `pinch`. A closed hand brings the thumb and index tips 12 mm apart (a full pinch); an open hand
 * holds them 11 cm apart. The palm faces down, away from the head, so it never opens the headset menu.
 */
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
  const p = pinch;
  const joints = Array.from({ length: 25 }, () => [p[0], p[1], p[2], 0, 0, 0, 1, 0.009]);
  const put = (j, dx, dy, dz) => {
    joints[j] = [p[0] + dx, p[1] + dy, p[2] + dz, 0, 0, 0, 1, 0.009];
  };
  // Wrist (joint 0).
  put(0, 0, -0.05, 0.055);
  // Thumb: base j1 to tip j4, thumb tip lands at the left of the pinch point.
  const t1 = [p[0] - 0.04, p[1] - 0.05, p[2] + 0.03];
  const t4 = pinched ? [p[0] - 0.006, p[1], p[2]] : [p[0] - 0.055, p[1] + 0.005, p[2] + 0.005];
  joints[1] = [...t1, 0, 0, 0, 1, 0.009];
  joints[4] = [...t4, 0, 0, 0, 1, 0.009];
  for (const j of [2, 3]) {
    const u = (j - 1) / 3;
    joints[j] = [
      t1[0] + (t4[0] - t1[0]) * u, t1[1] + (t4[1] - t1[1]) * u, t1[2] + (t4[2] - t1[2]) * u,
      0, 0, 0, 1, 0.009,
    ];
  }
  // Index: knuckle j6, tip j9 lands at the right of the pinch point, all bones collinear.
  const i6 = [p[0] - 0.024, p[1] - 0.05, p[2] - 0.028];
  const i9 = pinched ? [p[0] + 0.006, p[1], p[2]] : [p[0] + 0.055, p[1], p[2]];
  const idl = Math.hypot(i9[0] - i6[0], i9[1] - i6[1], i9[2] - i6[2]);
  const id = [(i9[0] - i6[0]) / idl, (i9[1] - i6[1]) / idl, (i9[2] - i6[2]) / idl];
  joints[6] = [...i6, 0, 0, 0, 1, 0.009];
  joints[9] = [...i9, 0, 0, 0, 1, 0.009];
  joints[5] = [i6[0] - id[0] * 0.025, i6[1] - id[1] * 0.025, i6[2] - id[2] * 0.025, 0, 0, 0, 1, 0.009];
  joints[7] = [i6[0] + id[0] * idl / 3, i6[1] + id[1] * idl / 3, i6[2] + id[2] * idl / 3, 0, 0, 0, 1, 0.009];
  joints[8] = [i6[0] + id[0] * idl * 2 / 3, i6[1] + id[1] * idl * 2 / 3, i6[2] + id[2] * idl * 2 / 3, 0, 0, 0, 1, 0.009];
  // Middle: knuckle j11 is 8.9 cm from the wrist; base j10 and tip j14 continue straight.
  put(11, 0, -0.05, -0.034);
  put(10, 0, -0.05, -0.009);
  put(14, 0, -0.05, -0.089);
  put(12, 0, -0.05, -0.0523);
  put(13, 0, -0.05, -0.0707);
  // Ring and little fingers, straight and relaxed.
  put(16, 0.012, -0.05, -0.030);
  put(15, 0.012, -0.05, -0.010);
  put(19, 0.012, -0.05, -0.080);
  put(17, 0.012, -0.05, -0.0467);
  put(18, 0.012, -0.05, -0.0633);
  put(21, 0.024, -0.05, -0.022);
  put(20, 0.024, -0.05, -0.004);
  put(24, 0.024, -0.05, -0.067);
  put(22, 0.024, -0.05, -0.037);
  put(23, 0.024, -0.05, -0.052);
  for (let j = 0; j < 25; j++) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    for (let k = 0; k < 8; k++) x.input[at + k] = joints[j][k];
  }
}

function clearHand(x, hand) {
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  for (let k = 0; k < abi.HAND_STRIDE; k++) x.input[base + k] = 0;
}

function halfView() {
  const fov = (70 * Math.PI) / 180;
  const f = 1 / Math.tan(fov / 2);
  return { wide: 1 / (f / (16 / 10)), high: 1 / f };
}

/** Desktop cursor that looks from the eye at a world point on the garden surface. */
function cursorForWorld(x, wx, wz) {
  const eye = [x.input[abi.IN_HEAD], x.input[abi.IN_HEAD + 1], x.input[abi.IN_HEAD + 2]];
  const dx = wx - eye[0];
  const dy = SURFACE_Y - eye[1];
  const dz = wz - eye[2];
  const { wide, high } = halfView();
  return [(dx / -dz) / wide, (dy / -dz) / high];
}

function setCursor(x, wx, wz, down = false) {
  const [cx, cy] = cursorForWorld(x, wx, wz);
  x.input[abi.IN_DESKTOP + abi.DESK_X] = cx;
  x.input[abi.IN_DESKTOP + abi.DESK_Y] = cy;
  x.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = down ? 1 : 0;
}

function normalize3(v) {
  const n = Math.hypot(v[0], v[1], v[2]) || 1;
  return [v[0] / n, v[1] / n, v[2] / n];
}

/** Quaternion turning -Z toward `dir`. */
function quatLook(dir) {
  const d = normalize3(dir);
  const dot = -d[2];
  if (dot > 0.9999) return [0, 0, 0, 1];
  const axis = normalize3([d[1], -d[0], 0]);
  const angle = Math.acos(Math.max(-1, Math.min(1, dot)));
  const s = Math.sin(angle / 2);
  return [axis[0] * s, axis[1] * s, axis[2] * s, Math.cos(angle / 2)];
}

function setPointer(x, index, active, origin, target) {
  const at = abi.IN_POINTERS + index * abi.POINTER_STRIDE;
  for (let k = 0; k < abi.POINTER_STRIDE; k++) x.input[at + k] = 0;
  if (!active) return;
  const dir = normalize3([
    target[0] - origin[0], SURFACE_Y - origin[1], target[2] - origin[2],
  ]);
  const quat = quatLook(dir);
  x.input[at] = abi.POINTER_RIGHT;
  x.input[at + 1] = origin[0];
  x.input[at + 2] = origin[1];
  x.input[at + 3] = origin[2];
  for (let k = 0; k < 4; k++) x.input[at + 4 + k] = quat[k];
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
    const n = x.e.zen_state(x.h, at, 16);
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, 16));
    return { n, words };
  };
}

function readEvents(x, counts) {
  const n = x.out[abi.OUT_EVENTS];
  assert.ok(n <= x.events.length / abi.EVENT_STRIDE);
  for (let i = 0; i < n; i++) {
    const kind = x.events[i * abi.EVENT_STRIDE + abi.EV_KIND];
    if (kind === abi.EVENT_SOUND) counts.sounds++;
    else if (kind === abi.EVENT_HAPTIC) counts.haptics++;
    counts.events++;
  }
}

function distance2(ax, az, bx, bz) {
  return Math.hypot(ax - bx, az - bz);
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

test('build script compiles Aura Zen to valid wasm and publishes site/xr/aura-zen.wasm', () => {
  assert.match(buildOutput, /Aura Zen XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-zen.wasm');
  assert.ok(existsSync(wasmPath), 'dist/aura-zen.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-zen.wasm should exist');
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-zen.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes);
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials',
    'bxr_free', 'zen_state', 'zen_ripple', 'zen_reset',
  ]) {
    assert.ok(exports.includes(name), `wasm should export ${name}`);
  }
});

test('bxr_boot reports bxr.abi v1, VR+AR+hands wants and 90 Hz target', async () => {
  const { e, h, cfg } = await inspectBoot(wasmBytes);
  assert.ok(typeof h === 'bigint' && h !== 0n, 'bxr_boot should return a handle');
  assert.equal(cfg[abi.CFG_VERSION], abi.VERSION);
  assert.equal(cfg[abi.CFG_VERSION], 1);
  assert.equal(cfg[abi.CFG_WANTS], abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(cfg[abi.CFG_TARGET_HZ], TARGET_HZ);
  assert.ok(cfg[abi.CFG_MAX_INSTANCES] >= 256, 'pool should have room for the whole garden');
  assert.ok(cfg[abi.CFG_MAX_DRAWS] >= 32);
  assert.ok(cfg[abi.CFG_MAX_EVENTS] >= 32);
  e.bxr_free(h);
});

test('fresh boot reports the garden pools, 90 Hz and an idle pond', async () => {
  const x = await Experience.load(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(x.targetHz, TARGET_HZ);
  const readState = makeStateReader(x);
  const { n, words } = readState();
  assert.equal(n, 16, 'zen_state should fill 16 words');
  assert.equal(words[S.timeMs], 0);
  assert.equal(words[S.targetHz], TARGET_HZ);
  assert.equal(words[S.frames], 0);
  assert.equal(words[S.ripples], 0);
  assert.equal(words[S.spawned], 0);
  assert.equal(words[S.pinches], 0);
  assert.equal(words[S.handMask], 0);
  assert.equal(words[S.koi], 6);
  assert.equal(words[S.attracted], 0);
  assert.equal(words[S.attractMs], 0);
  assert.ok(Math.abs(f32FromBits(words[S.attractX]) - POND_X) < 1e-5);
  assert.ok(Math.abs(f32FromBits(words[S.attractZ]) - (GARDEN_Z + POND_Z)) < 1e-5);
  assert.equal(words[S.fireflies], 32);
  assert.equal(words[S.embers], 24);
  assert.equal(words[S.resets], 0);
  assert.equal(words[S.blossoms], 16);
  x.free();
});

test('AR keeps pure black sky with soft moonlight and lantern lamp while VR/flat show the dark sky', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.input[abi.IN_TIME] = 1 / TARGET_HZ;
  x.frame();
  const arFrame = validateFrame(x, limits);
  assert.equal(x.out[abi.OUT_ENTITIES], 174, 'all garden pools should be pre-allocated');
  assert.equal(x.env[abi.ENV_EXPOSURE], 1);
  for (const base of [abi.ENV_SKY_TOP, abi.ENV_SKY_HORIZON, abi.ENV_SKY_GROUND]) {
    for (let k = 0; k < 3; k++) assert.equal(x.env[base + k], 0, `AR sky word ${base + k} should be pure black`);
  }
  assert.equal(x.env[abi.ENV_FOG_START], 0);
  assert.equal(x.env[abi.ENV_FOG_END], 0);
  assert.ok(x.env[abi.ENV_SUN_COLOR] > 0 && x.env[abi.ENV_SUN_COLOR + 1] > 0 && x.env[abi.ENV_SUN_COLOR + 2] > 0, 'soft moonlight should light the garden');
  assert.ok(x.env[abi.ENV_SUN_COLOR + 2] > x.env[abi.ENV_SUN_COLOR], 'moonlight should lean cool blue');
  const sunLen = Math.hypot(x.env[abi.ENV_SUN_DIR], x.env[abi.ENV_SUN_DIR + 1], x.env[abi.ENV_SUN_DIR + 2]);
  assert.ok(Math.abs(sunLen - 1) < 0.01, 'moon direction should be normalised');
  assert.ok(x.env[abi.ENV_LAMP_REACH] > 0.9, 'the stone lantern lamp should reach the sand');
  assert.ok(x.env[abi.ENV_LAMP_COLOR] > x.env[abi.ENV_LAMP_COLOR + 2], 'lantern lamp should be warm');
  const arDraws = arFrame.draws;

  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.input[abi.IN_TIME] = 2 / TARGET_HZ;
  x.frame();
  const vrFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR shows a deep midnight sky');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0);
  assert.ok(x.env[abi.ENV_SKY_GROUND] > 0);
  assert.ok(x.env[abi.ENV_FOG_END] > x.env[abi.ENV_FOG_START], 'VR has depth fog');
  assert.ok(x.env[abi.ENV_SUN_COLOR + 2] > 0);
  assert.equal(vrFrame.draws, arDraws, 'same garden groups draw in both modes');

  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });
  x.input[abi.IN_TIME] = 3 / TARGET_HZ;
  x.frame();
  validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0 && x.env[abi.ENV_SKY_HORIZON] > 0);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.input[abi.IN_TIME] = 4 / TARGET_HZ;
  x.frame();
  const arAgain = validateFrame(x, limits);
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(x.env[abi.ENV_FOG_START], 0);
  assert.equal(arAgain.draws, arDraws);
  x.free();
});

test('320 warm frames with a moving head and hovering hands keep WASM memory pages flat', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });

  const counts = { events: 0, sounds: 0, haptics: 0 };
  let maxSeen = 0;
  let minSeen = Infinity;
  let pages = 0;

  const step = (frame) => {
    const t = frame / TARGET_HZ;
    const head = [0.08 * Math.sin(t * 0.5), 1.6 + 0.035 * Math.sin(t * 0.8), 0.03 * Math.cos(t * 0.6)];
    const yaw = 0.20 * Math.sin(t * 0.42);
    writeHead(x, head, yaw);
    // Open hands drift above the sand and pond, so the hover reticles move without pinching.
    setTrackedHand(x, 0, [
      SAND_X + 0.10 * Math.sin(t * 1.1),
      GARDEN_Y + 0.16 + 0.03 * Math.sin(t * 1.7),
      GARDEN_Z + SAND_Z + 0.07 * Math.cos(t * 1.3),
    ], false);
    setTrackedHand(x, 1, [
      POND_X + 0.08 * Math.cos(t * 0.9),
      GARDEN_Y + 0.17 + 0.03 * Math.cos(t * 1.4),
      GARDEN_Z + POND_Z + 0.07 * Math.sin(t * 1.2),
    ], false);
    x.input[abi.IN_TIME] = t;
    x.input[abi.IN_DT] = DT;
    x.frame();
    const summary = validateFrame(x, limits);
    readEvents(x, counts);
    maxSeen = Math.max(maxSeen, summary.instances);
    minSeen = Math.min(minSeen, summary.instances);
  };

  for (let frame = 0; frame < 30; frame++) step(frame);
  pages = x.e.memory.buffer.byteLength;
  assert.ok(pages > 0);
  for (let frame = 30; frame < 350; frame++) {
    step(frame);
    assert.equal(x.e.memory.buffer.byteLength, pages, `WASM memory grew at warm frame ${frame}`);
  }

  const { words } = readState();
  assert.equal(words[S.targetHz], TARGET_HZ);
  assert.equal(words[S.frames], 350);
  assert.ok(Math.abs(words[S.timeMs] - Math.round((349 * DT) * 1000)) <= 15, `time_ms ${words[S.timeMs]} should track 350 frames at 90 Hz`);
  assert.equal(words[S.pinches], 0, 'hovering open hands must not pinch');
  assert.equal(words[S.handMask], 0, 'open hands are not pressing');
  assert.equal(words[S.attracted], 0, 'hovering hands do not attract koi');
  assert.ok(words[S.spawned] >= 2, 'warm sand pulses should have fired automatically');
  assert.ok(words[S.spawned] <= 6);
  assert.ok(words[S.ripples] > 0, 'at least one automatic sand ring should be expanding');
  assert.ok(words[S.ripples] <= 16);
  assert.equal(words[S.koi], 6);
  assert.equal(words[S.fireflies], 32);
  assert.equal(words[S.embers], 24);
  assert.equal(words[S.resets], 0);
  assert.ok(maxSeen >= 140, `expected the full garden drawn together, saw at most ${maxSeen}`);
  assert.ok(minSeen >= 100, `expected the garden to stay visible while the head moves, saw at least ${minSeen}`);
  assert.equal(counts.events, 0, 'calm hover frames should emit no sound or haptic events');
  x.free();
});

test('bare-hand pinches spawn cyan ripples, attract koi and clamp the gathering point into the pond', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const counts = { events: 0, sounds: 0, haptics: 0 };

  const step = (t, left, right, leftPinched = true, rightPinched = true) => {
    if (left) setTrackedHand(x, 0, left, leftPinched); else clearHand(x, 0);
    if (right) setTrackedHand(x, 1, right, rightPinched); else clearHand(x, 1);
    x.input[abi.IN_TIME] = t;
    x.input[abi.IN_DT] = DT;
    writeHead(x, [0, 1.6, 0], 0);
    x.frame();
    const summary = validateFrame(x, limits);
    readEvents(x, counts);
    return summary;
  };

  // Three idle frames: no hands, no ripples yet (the first automatic pulse is 0.15 s away).
  for (let f = 0; f < 3; f++) step(f * DT, null, null);
  let st = readState().words;
  assert.equal(st[S.pinches], 0);
  assert.equal(st[S.spawned], 0);
  assert.equal(st[S.ripples], 0);

  // Left hand pinches at the pond centre. Frame 3 is the first pinched frame: select.down fires once.
  const pondPoint = [POND_X, GARDEN_Y + 0.16, GARDEN_Z + POND_Z];
  let peak = 0;
  for (let f = 3; f < 8; f++) {
    const s = step(f * DT, pondPoint, null);
    peak = Math.max(peak, s.instances);
  }
  st = readState().words;
  assert.equal(st[S.pinches], 1, 'holding a pinch should count once');
  assert.equal(st[S.spawned], 2, 'one hand pinch spawns a pair of cyan rings');
  assert.equal(st[S.ripples], 2);
  assert.equal(st[S.attracted], 6, 'the pinch should draw all six koi');
  assert.ok(st[S.attractMs] > 3000 && st[S.attractMs] <= 3600);
  assert.ok(Math.abs(f32FromBits(st[S.attractX]) - POND_X) < 1e-3);
  assert.ok(Math.abs(f32FromBits(st[S.attractZ]) - (GARDEN_Z + POND_Z)) < 1e-3);
  assert.equal(st[S.handMask], 1, 'left hand is pinching near the garden');
  assert.equal(counts.haptics, 1, 'a pinch should buzz the pinching hand');
  assert.equal(counts.sounds, 1, 'a pinch should chime once');
  assert.ok(peak >= 142, `cyan rings and hand reticle should draw, saw ${peak}`);

  // Opening the hands and moving them away clears the mask and does not re-trigger.
  const far = [-0.90, 1.28, -0.45];
  for (let f = 8; f < 16; f++) step(f * DT, far, far, false, false);
  st = readState().words;
  assert.equal(st[S.pinches], 1);
  assert.equal(st[S.spawned], 3, 'one automatic sand pulse joins the two pinch rings');
  assert.equal(st[S.handMask], 0);
  assert.equal(st[S.attracted], 6, 'koi remain gathered while the attraction timer runs');

  // Right hand pinches over the raked sand, far from the pond centre: the gathering point clamps
  // to the pond's near rim while the ripple itself lands on the sand.
  const sandPoint = [SAND_X, GARDEN_Y + 0.15, GARDEN_Z + SAND_Z];
  for (let f = 16; f < 21; f++) step(f * DT, far, sandPoint, false, true);
  st = readState().words;
  assert.equal(st[S.pinches], 2);
  assert.equal(st[S.spawned], 5, 'one automatic sand pulse plus the two pinch pairs');
  assert.equal(st[S.attracted], 6);
  assert.equal(st[S.handMask], 2, 'right hand is pinching near the sand');
  const ax = f32FromBits(st[S.attractX]);
  const az = f32FromBits(st[S.attractZ]);
  const d = distance2(ax, az, POND_X, GARDEN_Z + POND_Z);
  assert.ok(Math.abs(d - ATTRACT_LIMIT) < 2e-3, `attraction should clamp to pond rim, distance ${d}`);
  assert.ok(ax < POND_X - 0.1, 'clamped point should lean toward the sand-side hand');
  assert.equal(counts.haptics, 2);
  assert.equal(counts.sounds, 2);

  // Open hands for a few frames let the pinch release; now both hands pinch on the same frame.
  for (let f = 21; f < 25; f++) step(f * DT, far, far, false, false);
  for (let f = 25; f < 29; f++) step(f * DT, pondPoint, sandPoint, true, true);
  for (let f = 29; f < 50; f++) step(f * DT, far, far, false, false);
  st = readState().words;
  assert.equal(st[S.pinches], 4, 'two simultaneous hand pinches should both register');
  assert.equal(st[S.spawned], 9, 'both hand pinches add four more rings');
  assert.equal(st[S.handMask], 0);
  assert.ok(st[S.frames] === 50);
  x.free();
});

test('desktop clicks and transient pointers pinches trigger ripples while hover does not', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });
  const counts = { events: 0, sounds: 0, haptics: 0 };

  const step = (frame) => {
    x.input[abi.IN_TIME] = frame * DT;
    x.input[abi.IN_DT] = DT;
    writeHead(x, [0, 1.6, 0], 0);
    x.frame();
    const summary = validateFrame(x, limits);
    readEvents(x, counts);
    return summary;
  };

  // Hover the cursor over the pond without pressing: nothing triggers.
  for (let f = 0; f < 6; f++) {
    setCursor(x, POND_X, GARDEN_Z + POND_Z, false);
    step(f);
  }
  let st = readState().words;
  assert.equal(st[S.pinches], 0, 'hovering without a click must not ripple');
  assert.equal(st[S.spawned], 0);
  assert.equal(st[S.attracted], 0);
  assert.equal(st[S.handMask], 0);

  // Press and hold over the pond: click edge triggers once, held mask stays lit.
  for (let f = 6; f < 12; f++) {
    setCursor(x, POND_X, GARDEN_Z + POND_Z, true);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.pinches], 1);
  assert.equal(st[S.spawned], 2);
  assert.equal(st[S.ripples], 2);
  assert.equal(st[S.attracted], 6);
  assert.equal(st[S.handMask], 4, 'pointer interaction sets the touch bit');
  assert.ok(Math.abs(f32FromBits(st[S.attractX]) - POND_X) < 1e-3);
  assert.ok(Math.abs(f32FromBits(st[S.attractZ]) - (GARDEN_Z + POND_Z)) < 1e-3);
  assert.equal(counts.haptics, 1);
  assert.equal(counts.sounds, 1);

  // Release, then click over the sand point: second ripple pair on the sand.
  for (let f = 12; f < 16; f++) {
    setCursor(x, SAND_X, GARDEN_Z + SAND_Z, false);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.pinches], 1);
  assert.equal(st[S.handMask], 0);
  for (let f = 16; f < 21; f++) {
    setCursor(x, SAND_X, GARDEN_Z + SAND_Z, true);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.pinches], 2);
  assert.equal(st[S.spawned], 5, 'one automatic sand pulse plus the two click pairs');
  assert.equal(st[S.handMask], 4);
  assert.equal(counts.haptics, 2);
  assert.equal(counts.sounds, 2);

  // Park the cursor off the garden, release the button, then use a transient pointer: each fresh
  // pointer press triggers once, and release/re-press triggers again.
  for (let f = 21; f < 24; f++) {
    setCursor(x, 0.9, 0.9, false);
    setPointer(x, 0, false, null, null);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.handMask], 0);

  const origin = [0.10, 1.45, -0.45];
  const pondWorld = [POND_X, 0, GARDEN_Z + POND_Z];
  for (let f = 24; f < 28; f++) {
    setCursor(x, 0.9, 0.9, false);
    setPointer(x, 0, true, origin, pondWorld);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.pinches], 3, 'a transient pointer press is a touch');
  assert.equal(st[S.handMask], 4);
  assert.equal(counts.haptics, 3);
  assert.equal(counts.sounds, 3);

  // Holding the pointer does not repeat; releasing and pressing again does.
  for (let f = 28; f < 31; f++) {
    setPointer(x, 0, false, null, null);
    step(f);
  }
  for (let f = 31; f < 35; f++) {
    setPointer(x, 0, true, origin, pondWorld);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.pinches], 4);
  assert.equal(st[S.spawned], 9, 'two pointer presses add four rings after the click pairs');
  assert.equal(st[S.handMask], 4);
  assert.equal(counts.haptics, 4);
  assert.equal(counts.sounds, 4);
  x.free();
});

test('zen_ripple, zen_state and zen_reset work from the host boundary', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const step = (frame) => {
    x.input[abi.IN_TIME] = frame * DT;
    x.input[abi.IN_DT] = DT;
    writeHead(x, [0, 1.6, 0], 0);
    x.frame();
    validateFrame(x, limits);
  };

  // Export before any frame: spawns two cyan rings and aims the koi at the world point.
  x.e.zen_ripple(x.h, POND_X, GARDEN_Z + POND_Z);
  let { n, words: st } = readState();
  assert.equal(n, 16);
  assert.equal(st[S.ripples], 2);
  assert.equal(st[S.spawned], 2);
  assert.equal(st[S.pinches], 0);
  assert.ok(st[S.attractMs] > 3500);
  assert.ok(Math.abs(f32FromBits(st[S.attractX]) - POND_X) < 1e-3);
  assert.ok(Math.abs(f32FromBits(st[S.attractZ]) - (GARDEN_Z + POND_Z)) < 1e-3);

  for (let f = 0; f < 9; f++) step(f);
  st = readState().words;
  assert.equal(st[S.frames], 9);
  assert.equal(st[S.spawned], 2, 'auto pulse has not fired before 0.15 s');
  assert.equal(st[S.attracted], 6);
  assert.ok(st[S.timeMs] > 80 && st[S.timeMs] < 110);

  // A point outside the tray is clamped onto it, and the attraction clamps into the pond.
  x.e.zen_ripple(x.h, 12.0, 9.0);
  st = readState().words;
  assert.equal(st[S.ripples], 4);
  assert.equal(st[S.spawned], 4);
  const fx = f32FromBits(st[S.attractX]);
  const fz = f32FromBits(st[S.attractZ]);
  const d = distance2(fx, fz, POND_X, GARDEN_Z + POND_Z);
  assert.ok(Math.abs(d - ATTRACT_LIMIT) < 2e-3, 'far ripple should still attract into the pond');
  assert.ok(fx > POND_X && fz > GARDEN_Z + POND_Z, 'clamped point should lean toward the far corner');
  assert.ok(fx <= 0.65 && fz <= GARDEN_Z + 0.45, 'clamped point stays on the tray');
  step(9);
  st = readState().words;
  assert.equal(st[S.frames], 10);

  // Reset clears pools, timers and attraction, counts the reset and keeps the frame counter.
  x.e.zen_reset(x.h);
  st = readState().words;
  assert.equal(st[S.timeMs], 0);
  assert.equal(st[S.frames], 10);
  assert.equal(st[S.ripples], 0);
  assert.equal(st[S.spawned], 0);
  assert.equal(st[S.pinches], 0);
  assert.equal(st[S.attracted], 0);
  assert.equal(st[S.attractMs], 0);
  assert.equal(st[S.handMask], 0);
  assert.equal(st[S.resets], 1);
  assert.ok(Math.abs(f32FromBits(st[S.attractX]) - POND_X) < 1e-3);

  for (let f = 10; f < 32; f++) step(f);
  st = readState().words;
  assert.equal(st[S.frames], 32);
  assert.equal(st[S.resets], 1);
  assert.ok(st[S.timeMs] > 220, 'time restarts after reset');
  assert.ok(st[S.spawned] >= 1, 'automatic sand pulses resume after reset');
  assert.ok(st[S.ripples] > 0);
  x.e.zen_reset(x.h);
  st = readState().words;
  assert.equal(st[S.resets], 2);
  assert.equal(st[S.frames], 32);
  assert.equal(st[S.ripples], 0);
  x.free();
});

test('opening the headset menu freezes meditation time, ripples and pinches', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const step = (frame) => {
    x.input[abi.IN_TIME] = frame * DT;
    x.input[abi.IN_DT] = DT;
    writeHead(x, [0, 1.6, 0], 0);
    x.frame();
    validateFrame(x, limits);
  };
  for (let f = 0; f < 20; f++) {
    clearHand(x, 0);
    clearHand(x, 1);
    step(f);
  }
  let st = readState().words;
  const frozen = { timeMs: st[S.timeMs], spawned: st[S.spawned], frames: st[S.frames] };
  assert.ok(frozen.timeMs > 190);
  assert.ok(frozen.spawned >= 1);

  x.input[abi.IN_MENU_OPEN] = 1;
  const sandPoint = [SAND_X, GARDEN_Y + 0.15, GARDEN_Z + SAND_Z];
  for (let f = 20; f < 30; f++) {
    setTrackedHand(x, 0, sandPoint, true);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.timeMs], frozen.timeMs, 'menu pause freezes the garden clock');
  assert.equal(st[S.spawned], frozen.spawned, 'no auto pulses while paused');
  assert.equal(st[S.pinches], 0, 'pinches do not trigger while paused');
  assert.equal(st[S.attracted], 0);
  assert.equal(st[S.frames], frozen.frames + 10, 'frames still tick for the host while paused');

  x.input[abi.IN_MENU_OPEN] = 0;
  for (let f = 30; f < 45; f++) {
    setTrackedHand(x, 0, sandPoint, true);
    step(f);
  }
  st = readState().words;
  assert.ok(st[S.timeMs] > frozen.timeMs, 'closing the menu resumes time');
  assert.equal(st[S.pinches], 0, 'a pinch held through the pause does not fire on resume');
  for (let f = 45; f < 55; f++) {
    setTrackedHand(x, 0, sandPoint, true);
    step(f);
  }
  st = readState().words;
  assert.equal(st[S.pinches], 0);
  x.free();
});

test('mesh and material sync hands a renderer valid additive garden geometry', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.input[abi.IN_TIME] = DT;
  x.frame();
  validateFrame(x, limits);
  const meshCount = x.out[abi.OUT_MESH_COUNT];
  const materialCount = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(meshCount >= 8, `expected tray, sand, pond, ring, halo, box, capsule, blossom and fin meshes, got ${meshCount}`);
  assert.ok(materialCount >= 5, `expected stone, sand, water, glow, halo and ring materials, got ${materialCount}`);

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
  assert.ok(totalVerts >= 500 && totalIndices >= 1000, 'garden meshes should carry real geometry');
  x.e.blood_free(infoAt, abi.MESH_INFO_WORDS * 4);

  const matAt = alloc(x, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  x.e.bxr_copy_materials(x.h, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  const mats = new Float32Array(x.e.memory.buffer, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  const shades = new Set();
  let additive = 0;
  let lamped = 0;
  let soft = 0;
  for (let m = 0; m < materialCount; m++) {
    const at = m * abi.MATERIAL_STRIDE;
    for (let k = 0; k < abi.MATERIAL_STRIDE; k++) {
      assert.ok(Number.isFinite(mats[at + k]), `material ${m} word ${k} should be finite`);
    }
    const shade = mats[at + abi.MAT_SHADE];
    const flags = mats[at + abi.MAT_FLAGS];
    shades.add(shade);
    assert.ok((flags & abi.MATF_ADDITIVE) !== 0, `material ${m} should be additive for XREAL Aura optics`);
    assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, `material ${m} should not write depth`);
    if ((flags & abi.MATF_ADDITIVE) !== 0) additive++;
    if ((flags & abi.MATF_LAMP) !== 0) lamped++;
    if ((flags & abi.MATF_SOFT) !== 0) soft++;
    if (shade === abi.SHADE_UNLIT) {
      assert.ok((flags & abi.MATF_TWO_SIDED) !== 0, 'rings and fins should be two-sided');
    }
  }
  assert.ok(shades.has(abi.SHADE_LIT), 'stone, sand and water use lit shading');
  assert.ok(shades.has(abi.SHADE_GLOW), 'bark, blossoms, koi and lantern use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'sand rings, pond rings and ripples use unlit shading');
  assert.ok(additive === materialCount);
  assert.ok(lamped >= 2, 'sand and stone should take the lantern lamp');
  assert.ok(soft >= 1, 'halos should use the soft glow shader');
  x.e.blood_free(matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4);
  x.free();
});
