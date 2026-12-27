// Verifies the standalone Blood Aura IMAX Cinema stage at xr-engine/cinema: builds it to wasm,
// checks the bxr.abi v1 boot contract, simulates XREAL Aura frames, drives cinema_command /
// cinema_state across every screen shape, environ and control, and exercises touch interactions.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-cinema.mjs');
const wasmPath = resolve(root, 'dist/aura-cinema.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-cinema.wasm');

const CMD_CURVE = 0;
const CMD_ASPECT = 1;
const CMD_ENV = 2;
const CMD_SIZE = 3;
const CMD_AMBIENT = 4;
const CMD_DISTANCE = 5;
const CMD_LUMINANCE = 6;
const CMD_SCRUB = 7;
const CMD_CYCLE_ASPECT = 8;
const CMD_CYCLE_ENV = 9;
const CMD_RESET = 10;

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

function quatYaw(yaw) {
  return [0, Math.sin(yaw / 2), 0, Math.cos(yaw / 2)];
}

function quatFromTo(from, to) {
  const dot = from[0] * to[0] + from[1] * to[1] + from[2] * to[2];
  if (dot > 0.99999) return [0, 0, 0, 1];
  const cross = [
    from[1] * to[2] - from[2] * to[1],
    from[2] * to[0] - from[0] * to[2],
    from[0] * to[1] - from[1] * to[0],
  ];
  const q = [cross[0], cross[1], cross[2], 1 + dot];
  const len = Math.hypot(...q);
  return q.map((v) => v / len);
}

function normalize(v) {
  const len = Math.hypot(...v);
  return v.map((x) => x / len);
}

function addScaled(a, b, s) {
  return [a[0] + b[0] * s, a[1] + b[1] * s, a[2] + b[2] * s];
}

function setupInput(x, { mode = abi.MODE_AR, blend = abi.BLEND_ADDITIVE, headPos = [0, 1.6, 0], yaw = 0 } = {}) {
  x.input.fill(0);
  x.input[abi.IN_DT] = 1 / 90;
  x.input[abi.IN_TIME] = 0;
  x.input[abi.IN_VIEW_COUNT] = 1;
  x.input[abi.IN_MODE] = mode;
  x.input[abi.IN_DEVICE] = abi.DEVICE_ANDROID_XR;
  x.input[abi.IN_REFRESH_HZ] = 90;
  x.input[abi.IN_BLEND] = blend;
  x.input[abi.IN_BEAT] = abi.NO_BEAT;
  writeHead(x, headPos, yaw);
}

function writeHead(x, pos, yaw) {
  const quat = quatYaw(yaw);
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

function setController(x, hand, pos, aimTarget, { trigger = false, squeeze = false, buttons = 0 } = {}) {
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  const dir = normalize([aimTarget[0] - pos[0], aimTarget[1] - pos[1], aimTarget[2] - pos[2]]);
  const quat = quatFromTo([0, 0, -1], dir);
  x.input[base + abi.HAND_KIND] = abi.HAND_CONTROLLER;
  x.input[base + abi.HAND_TRACKED] = abi.TRACKED_GRIP | abi.TRACKED_AIM;
  x.input[base + abi.HAND_BUTTONS] = buttons;
  x.input[base + abi.HAND_TRIGGER] = trigger ? 1 : 0;
  x.input[base + abi.HAND_SQUEEZE] = squeeze ? 1 : 0;
  for (let k = 0; k < 3; k++) x.input[base + abi.HAND_GRIP + k] = pos[k];
  for (let k = 0; k < 4; k++) x.input[base + abi.HAND_GRIP + 3 + k] = quat[k];
  for (let k = 0; k < 3; k++) x.input[base + abi.HAND_AIM + k] = pos[k];
  for (let k = 0; k < 4; k++) x.input[base + abi.HAND_AIM + 3 + k] = quat[k];
}

function setTrackedHand(x, hand, pos, aimTarget) {
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  const dir = normalize([aimTarget[0] - pos[0], aimTarget[1] - pos[1], aimTarget[2] - pos[2]]);
  const quat = quatFromTo([0, 0, -1], dir);
  x.input[base + abi.HAND_KIND] = abi.HAND_TRACKED_HAND;
  x.input[base + abi.HAND_TRACKED] = abi.TRACKED_GRIP | abi.TRACKED_AIM | abi.TRACKED_JOINTS;
  x.input[base + abi.HAND_TRIGGER] = 0;
  x.input[base + abi.HAND_SQUEEZE] = 0;
  for (let k = 0; k < 3; k++) x.input[base + abi.HAND_GRIP + k] = pos[k];
  for (let k = 0; k < 4; k++) x.input[base + abi.HAND_GRIP + 3 + k] = quat[k];
  for (let k = 0; k < 3; k++) x.input[base + abi.HAND_AIM + k] = pos[k];
  for (let k = 0; k < 4; k++) x.input[base + abi.HAND_AIM + 3 + k] = quat[k];
  for (let j = 0; j < 25; j++) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    x.input[at] = pos[0] + (j % 5) * 0.008;
    x.input[at + 1] = pos[1] + Math.floor(j / 5) * 0.008;
    x.input[at + 2] = pos[2] - 0.02;
    x.input[at + 3] = 0;
    x.input[at + 4] = 0;
    x.input[at + 5] = 0;
    x.input[at + 6] = 1;
    x.input[at + 7] = 0.009;
  }
}

/**
 * A bare hand whose thumb and index tips pinch at `pinch` (25 joints, ~9 cm hand, index/thumb pinched).
 * Exercises the same bare-hand tracker path the XREAL Aura hand tracking uses.
 */
function setBarePinchHand(x, hand, pinch, pinched = true) {
  const [px, py, pz] = pinch;
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  x.input[base + abi.HAND_KIND] = abi.HAND_TRACKED_HAND;
  x.input[base + abi.HAND_TRACKED] = abi.TRACKED_GRIP | abi.TRACKED_AIM | abi.TRACKED_JOINTS;
  x.input[base + abi.HAND_TRIGGER] = 0;
  x.input[base + abi.HAND_SQUEEZE] = 0;
  const dir = normalize([0, 0.3, -0.95]);
  const quat = quatFromTo([0, 0, -1], dir);
  for (let k = 0; k < 3; k++) x.input[base + abi.HAND_GRIP + k] = px;
  for (let k = 0; k < 3; k++) x.input[base + abi.HAND_AIM + k] = px;
  x.input[base + abi.HAND_GRIP + 1] = py + 0.05;
  x.input[base + abi.HAND_AIM + 1] = py + 0.05;
  for (let k = 0; k < 4; k++) {
    x.input[base + abi.HAND_GRIP + 3 + k] = quat[k];
    x.input[base + abi.HAND_AIM + 3 + k] = quat[k];
  }
  const wrist = [px, py - 0.09, pz + 0.04];
  const joints = new Array(25).fill(null).map(() => [...wrist, 0, 0, 0, 1, 0.009]);
  joints[0] = [...wrist, 0, 0, 0, 1, 0.010];
  // Thumb chain 1..4: curling in so joint 4 sits just behind the pinch point.
  joints[1] = [...addScaled(wrist, [-0.03, 0.03, -0.01], 1), 0, 0, 0, 1, 0.009];
  joints[2] = [...addScaled(wrist, [-0.05, 0.055, -0.03], 1), 0, 0, 0, 1, 0.009];
  joints[3] = [...addScaled(wrist, [-0.035, 0.075, -0.035], 1), 0, 0, 0, 1, 0.009];
  joints[4] = pinched ? [px - 0.004, py, pz, 0, 0, 0, 1, 0.008] : [px - 0.045, py + 0.04, pz, 0, 0, 0, 1, 0.008];
  // Index chain 5..9: straight line from its base to the index tip just ahead of the pinch point.
  const indexBase = addScaled(wrist, [-0.03, 0.028, -0.012], 1);
  const indexTip = pinched ? [px + 0.004, py, pz] : [px + 0.045, py + 0.015, pz];
  for (let j = 5; j <= 9; j++) {
    const f = (j - 5) / 4;
    joints[j] = [...addScaled(indexBase, indexTip.map((v, k) => v - indexBase[k]), f), 0, 0, 0, 1, 0.009];
  }
  // Middle chain 10..14 curls the finger (sets hand size ~6 cm, avoids the open-palm menu gesture).
  const midBase = [px, py - 0.044, pz + 0.032];
  const midPts = [
    midBase,
    addScaled(midBase, [0, 0.005, -0.018], 1),
    addScaled(midBase, [0, 0.010, -0.036], 1),
    addScaled(midBase, [0, 0.030, -0.036], 1),
    addScaled(midBase, [0, 0.030, -0.054], 1),
  ];
  for (let j = 0; j < 5; j++) joints[10 + j] = [...midPts[j], 0, 0, 0, 1, 0.009];
  // Ring 15..19 and little 20..24 rest loosely beside the middle finger.
  const ringBase = [px + 0.024, py - 0.045, pz + 0.038];
  for (let j = 15; j <= 19; j++) {
    const f = (j - 15) / 4;
    joints[j] = [...addScaled(ringBase, [0.004, 0.03, -0.065], f), 0, 0, 0, 1, 0.009];
  }
  const littleBase = [px + 0.044, py - 0.05, pz + 0.043];
  for (let j = 20; j <= 24; j++) {
    const f = (j - 20) / 4;
    joints[j] = [...addScaled(littleBase, [0.012, 0.028, -0.052], f), 0, 0, 0, 1, 0.009];
  }
  for (let j = 0; j < 25; j++) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    for (let k = 0; k < 8; k++) x.input[at + k] = joints[j][k];
  }
}

function validateFrame(x, limits) {
  const draws = x.out[abi.OUT_DRAWS];
  const instances = x.out[abi.OUT_INSTANCES];
  const meshes = x.out[abi.OUT_MESH_COUNT];
  const materials = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(draws > 0, 'expected non-zero draw commands');
  assert.ok(instances > 0, 'expected non-zero instances');
  assert.ok(draws <= limits.maxDraws, `draws ${draws} exceed configured ${limits.maxDraws}`);
  assert.ok(instances <= limits.maxInstances, `instances ${instances} exceed configured ${limits.maxInstances}`);
  assert.ok(x.out[abi.OUT_TRIANGLES] > 0, 'expected non-zero triangles');
  assert.ok(materials > 0 && materials <= abi.MAX_MATERIALS);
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
    covered += count;
  }
  assert.equal(covered, instances, 'draw ranges should cover every instance exactly once');
  return { draws, instances, triangles: x.out[abi.OUT_TRIANGLES] };
}

async function bootExperience(bytes) {
  return Experience.load(bytes);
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

function cinemaHelpers(x) {
  const alloc = (words) => x.e.blood_alloc(Math.max(words, 1) * 4, 16) >>> 0;
  const stateAt = alloc(16);
  const state = () => {
    const n = x.e.cinema_state(x.h, stateAt, 16);
    assert.equal(n, 16);
    return Array.from(new Uint32Array(x.e.memory.buffer, stateAt, 16));
  };
  const command = (op, val = 0) => x.e.cinema_command(x.h, op, val);
  return { alloc, state, command };
}

test('build script compiles xr-engine/cinema to valid wasm, publishes site asset and keeps root workspace intact', () => {
  assert.match(buildOutput, /Blood Aura Cinema wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  const uncompressed = /uncompressed:\s*(\d+) bytes/.exec(buildOutput);
  const gzipped = /gzipped:\s*(\d+) bytes/.exec(buildOutput);
  assert.ok(uncompressed && Number(uncompressed[1]) > 50_000, 'expected a substantial cinema wasm');
  assert.ok(gzipped && Number(gzipped[1]) > 20_000, 'expected gzip size in report');
  assert.ok(existsSync(wasmPath), 'dist/aura-cinema.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-cinema.wasm should exist');
  assert.equal(statSync(wasmPath).size, Number(uncompressed[1]));
  assert.ok(statSync(wasmPath).size > 10_000);
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-cinema.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes, 'site copy should match dist wasm');

  const workspace = readFileSync(resolve(root, 'xr-engine/cinema/workspace.blood'), 'utf8');
  assert.match(workspace, /\.\.\/\.\.\/vendor\/blood-xr\/engine\/\*/);
  assert.match(workspace, /toolchain:\s*"0\.0\.22"/);
  const rootWorkspace = readFileSync(resolve(root, 'workspace.blood'), 'utf8');
  assert.match(rootWorkspace, /"xr-engine"/);
  assert.ok(!rootWorkspace.includes('cinema'), 'root workspace.blood must not be modified for cinema');
});

test('bxr_boot reports bxr.abi v1, XREAL Aura wants and 90 Hz cinema target', async () => {
  const { e, h, cfg } = await inspectBoot(wasmBytes);
  assert.ok(typeof h === 'bigint' && h !== 0n, 'bxr_boot should return a handle');
  for (const name of ['bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_copy_text', 'bxr_loaded', 'bxr_restore', 'bxr_free', 'cinema_command', 'cinema_state']) {
    assert.equal(typeof e[name], 'function', `expected export ${name}`);
  }
  assert.equal(cfg[abi.CFG_VERSION], abi.VERSION);
  assert.equal(cfg[abi.CFG_VERSION], 1);
  assert.equal(cfg[abi.CFG_WANTS], abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS | abi.WANT_ANCHORS);
  assert.ok((cfg[abi.CFG_WANTS] & abi.WANT_VR) !== 0, 'stage should support VR preview');
  assert.ok((cfg[abi.CFG_WANTS] & abi.WANT_AR) !== 0, 'stage should request AR passthrough');
  assert.ok((cfg[abi.CFG_WANTS] & abi.WANT_HANDS) !== 0, 'stage should request bare-hand tracking');
  assert.ok((cfg[abi.CFG_WANTS] & abi.WANT_ANCHORS) !== 0, 'stage should request room anchors');
  assert.equal(cfg[abi.CFG_TARGET_HZ], 90);
  assert.equal(cfg[abi.CFG_MAX_INSTANCES], 4096);
  assert.equal(cfg[abi.CFG_MAX_DRAWS], 512);
  assert.equal(cfg[abi.CFG_MAX_EVENTS], 128);
  e.bxr_free(h);
});

test('steps AR additive and VR opaque frames with valid draws, mesh sync and materials', async () => {
  const x = await bootExperience(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS | abi.WANT_ANCHORS);
  assert.equal(x.targetHz, 90);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  setController(x, 1, [0.85, 1.25, -0.4], [0.85, 1.25, -2.0]);
  setTrackedHand(x, 0, [-0.85, 1.3, -0.4], [-0.85, 1.3, -2.0]);

  let maxSeen = 0;
  let sawEvents = 0;
  for (let frame = 0; frame < 45; frame++) {
    const yaw = Math.sin(frame * 0.07) * 0.2;
    const headPos = [Math.sin(frame * 0.04) * 0.03, 1.6 + Math.sin(frame * 0.06) * 0.01, 0];
    x.input[abi.IN_TIME] = frame / 90;
    x.input[abi.IN_DT] = 1 / 90;
    writeHead(x, headPos, yaw);
    x.frame();
    const summary = validateFrame(x, limits);
    maxSeen = Math.max(maxSeen, summary.instances);
    sawEvents += x.out[abi.OUT_EVENTS];
  }
  assert.ok(maxSeen >= 100, `expected screen, rim halo and control pools; saw ${maxSeen}`);
  assert.ok(sawEvents <= x.events.length / abi.EVENT_STRIDE);

  // VR preview draws bare hands and the whole stage.
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  for (let frame = 0; frame < 10; frame++) {
    x.input[abi.IN_TIME] = frame / 90;
    x.input[abi.IN_DT] = 1 / 90;
    writeHead(x, [0, 1.6, 0], 0);
    x.frame();
    validateFrame(x, limits);
  }

  // Mesh and material sync works for a real renderer.
  assert.ok(x.out[abi.OUT_MESH_COUNT] > 0);
  const scratch = x.e.blood_alloc(abi.MESH_INFO_WORDS * 4, 16) >>> 0;
  x.e.bxr_mesh_info(x.h, 0, scratch, abi.MESH_INFO_WORDS);
  const meshInfo = Array.from(new Uint32Array(x.e.memory.buffer, scratch, abi.MESH_INFO_WORDS));
  assert.ok(meshInfo[0] > 0 && meshInfo[1] > 0, 'first mesh should have vertices and indices');
  const vertices = new Float32Array(meshInfo[0] * abi.VERTEX_STRIDE);
  const indices = new Uint32Array(meshInfo[1]);
  const vAt = x.e.blood_alloc(vertices.length * 4, 16) >>> 0;
  const iAt = x.e.blood_alloc(indices.length * 4, 16) >>> 0;
  x.e.bxr_copy_mesh(x.h, 0, vAt, vertices.length, iAt, indices.length);
  const copiedV = new Float32Array(x.e.memory.buffer, vAt, vertices.length);
  const copiedI = new Uint32Array(x.e.memory.buffer, iAt, indices.length);
  assert.ok(copiedV.length > 0 && Array.from(copiedV).every((v) => Number.isFinite(v)));
  assert.ok(copiedI.length > 0);
  const matAt = x.e.blood_alloc(abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4, 16) >>> 0;
  x.e.bxr_copy_materials(x.h, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  const mats = new Float32Array(x.e.memory.buffer, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  assert.ok(Number.isFinite(mats[abi.MAT_SHADE]));
  assert.equal(typeof x.e.bxr_copy_text, 'function');
  x.e.bxr_free(x.h);
});

test('cinema_command / cinema_state mutate curvature, aspect, size, env, distance, ambient, luminance and scrub', async () => {
  const x = await bootExperience(wasmBytes);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const { state, command } = cinemaHelpers(x);

  let s = state();
  assert.equal(s[0], 1, 'ABI version');
  assert.equal(s[1], 0, 'default env is Additive Void');
  assert.equal(s[2], 0, 'default aspect 16:9');
  assert.equal(s[3], 3800, 'default curvature 38 deg');
  assert.equal(s[4], 240, 'default size 240 inch');
  assert.equal(s[5], 800, 'default ambient 0.80');
  assert.equal(s[6], 4600, 'default distance 4.6 m');
  assert.ok(s[7] > 400 && s[7] <= 1000, 'smoothed luminance is live');
  assert.equal(s[10], 0xffffffff, 'no control active at rest');
  assert.equal(s[11], 90, 'target Hz');
  assert.ok(s[12] > 4000 && s[12] < 7000, 'derived screen width in mm');
  assert.equal(s[13], 1778, '16:9 aspect permille');
  assert.equal(s[14], 0, 'scrub starts at zero');
  assert.equal(s[15], 0, 'command counter starts at zero');

  // Curvature: flat 0 -> deep 50 IMAX curve, clamped both ways.
  assert.equal(command(CMD_CURVE, 50), 0);
  assert.equal(state()[3], 5000);
  assert.equal(command(CMD_CURVE, 72), 0);
  assert.equal(state()[3], 5000, 'curve clamps to 50 deg');
  assert.equal(command(CMD_CURVE, -14), 0);
  assert.equal(state()[3], 0, 'curve clamps to 0 deg (flat)');
  assert.equal(command(CMD_CURVE, 27.5), 0);
  assert.equal(state()[3], 2750);

  // Aspect ratios: 16:9 -> 21:9 -> 2.39:1 and cycle wrapping.
  assert.equal(command(CMD_ASPECT, 1), 0);
  assert.equal(state()[2], 1);
  assert.equal(state()[13], 2333);
  assert.equal(command(CMD_ASPECT, 2), 0);
  assert.equal(state()[2], 2);
  assert.equal(state()[13], 2390);
  assert.equal(command(CMD_ASPECT, 9), 0);
  assert.equal(state()[2], 2, 'aspect index clamps to 2');
  assert.equal(command(CMD_CYCLE_ASPECT, 0), 0);
  assert.equal(state()[2], 0, 'aspect cycles back to 16:9');
  assert.equal(command(CMD_CYCLE_ASPECT, 0), 0);
  assert.equal(state()[2], 1);

  // Diagonal size 100..300 inches drives the derived screen width.
  assert.equal(command(CMD_SIZE, 100), 0);
  const width100 = state()[12];
  assert.equal(state()[4], 100);
  assert.equal(command(CMD_SIZE, 300), 0);
  assert.equal(state()[4], 300);
  const width300 = state()[12];
  assert.ok(width300 > width100 * 2.8, 'screen width scales with 100" -> 300" diagonal');
  assert.equal(command(CMD_SIZE, 42), 0);
  assert.equal(state()[4], 100, 'size clamps low');
  assert.equal(command(CMD_SIZE, 900), 0);
  assert.equal(state()[4], 300, 'size clamps high');
  assert.equal(command(CMD_SIZE, 200), 0);
  assert.equal(state()[4], 200);

  // Four theater environs and cycling.
  for (const env of [1, 2, 3, 0]) {
    assert.equal(command(CMD_ENV, env), 0);
    assert.equal(state()[1], env);
  }
  assert.equal(command(CMD_ENV, 3), 0);
  assert.equal(command(CMD_CYCLE_ENV, 0), 0);
  assert.equal(state()[1], 0, 'environment cycle wraps 3 -> 0');
  assert.equal(command(CMD_ENV, 99), 0);
  assert.equal(state()[1], 3, 'environment clamps to 3');

  // Distance, ambient glow and luminance.
  assert.equal(command(CMD_DISTANCE, 6.25), 0);
  assert.equal(state()[6], 6250);
  assert.equal(command(CMD_DISTANCE, 1), 0);
  assert.equal(state()[6], 2000);
  assert.equal(command(CMD_DISTANCE, 20), 0);
  assert.equal(state()[6], 8000);
  assert.equal(command(CMD_DISTANCE, 3.5), 0);
  assert.equal(command(CMD_AMBIENT, 0.35), 0);
  assert.equal(state()[5], 350);
  assert.equal(command(CMD_AMBIENT, 2), 0);
  assert.equal(state()[5], 1000);
  assert.equal(command(CMD_AMBIENT, -1), 0);
  assert.equal(state()[5], 0);
  assert.equal(command(CMD_AMBIENT, 0.8), 0);

  assert.equal(command(CMD_LUMINANCE, 0.08), 0);
  for (let i = 0; i < 100; i++) { x.input[abi.IN_TIME] = i / 90; x.frame(); }
  const lumLow = state()[7];
  assert.equal(command(CMD_LUMINANCE, 1.0), 0);
  for (let i = 100; i < 220; i++) { x.input[abi.IN_TIME] = i / 90; x.frame(); }
  const lumHigh = state()[7];
  assert.ok(lumLow < 250, `low luminance should dim the screen and halo, saw ${lumLow}`);
  assert.ok(lumHigh > lumLow + 300, `high luminance should brighten the screen and halo, saw ${lumLow} -> ${lumHigh}`);

  // Scrub timeline, reset and unknown opcode.
  assert.equal(command(CMD_SCRUB, 0.25), 0);
  s = state();
  assert.ok(s[14] >= 248 && s[14] <= 252, `scrub should be 250 permille, saw ${s[14]}`);
  assert.equal(command(99, 1), 1, 'unknown opcode fails');
  const beforeCount = state()[15];
  assert.equal(command(CMD_RESET, 0), 0);
  s = state();
  assert.equal(s[1], 0);
  assert.equal(s[2], 0);
  assert.equal(s[3], 3800);
  assert.equal(s[4], 240);
  assert.equal(s[5], 800);
  assert.equal(s[6], 4600);
  assert.equal(s[14], 0);
  assert.equal(s[15] >= beforeCount, true, 'successful commands increment counter');
  x.e.bxr_free(x.h);
});

test('all four environs, aspect ratios, sizes and curves render valid frames over additive passthrough and VR', async () => {
  const x = await bootExperience(wasmBytes);
  const { state, command } = cinemaHelpers(x);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  setController(x, 0, [0.8, 1.2, -0.4], [0.8, 1.2, -2.0]);
  setController(x, 1, [-0.8, 1.2, -0.4], [-0.8, 1.2, -2.0]);

  const frame = () => { x.frame(); return validateFrame(x, limits); };
  const setEnv = (env) => { assert.equal(command(CMD_ENV, env), 0); };

  // Additive Void: pure black environment even in VR.
  setEnv(0);
  for (let i = 0; i < 4; i++) frame();
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(x.env[abi.ENV_SKY_GROUND], 0);
  assert.equal(x.env[abi.ENV_SUN_COLOR], 0);
  const voidInstances = x.out[abi.OUT_INSTANCES];

  // Starfield Dome: sky fills in, curved geodesic rings + starfield appear.
  setEnv(1);
  for (let i = 0; i < 6; i++) frame();
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'starfield VR sky top');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'starfield horizon glow');
  assert.ok(x.env[abi.ENV_SKY_GROUND] > 0, 'starfield VR ground');
  const starInstances = x.out[abi.OUT_INSTANCES];
  assert.ok(starInstances >= voidInstances + 20, `starfield should add dome stars and rings (${voidInstances} -> ${starInstances})`);

  // Crimson Aurora: crimson horizon with luminous ribbon curtains.
  setEnv(2);
  for (let i = 0; i < 6; i++) frame();
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'aurora sky horizon');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > x.env[abi.ENV_SKY_HORIZON + 1] * 3, 'aurora horizon is crimson');
  const auroraInstances = x.out[abi.OUT_INSTANCES];
  assert.ok(auroraInstances >= voidInstances + 8, `crimson aurora should add ribbons (${voidInstances} -> ${auroraInstances})`);

  // Midnight Drive-In: night sky, moon, stars, cars, tail lights, speaker posts and ground.
  setEnv(3);
  for (let i = 0; i < 6; i++) frame();
  assert.ok(x.env[abi.ENV_SKY_TOP + 2] > x.env[abi.ENV_SKY_TOP], 'drive-in sky is midnight blue');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'drive-in horizon');
  const driveInstances = x.out[abi.OUT_INSTANCES];
  assert.ok(driveInstances >= voidInstances + 25, `drive-in should add cars, posts and moon (${voidInstances} -> ${driveInstances})`);

  // Sweep every aspect, size extreme, curve extreme and environ in VR.
  for (const env of [0, 1, 2, 3]) {
    setEnv(env);
    for (const aspect of [0, 1, 2]) {
      command(CMD_ASPECT, aspect);
      for (const size of [100, 300]) {
        command(CMD_SIZE, size);
        for (const curve of [0, 50]) {
          command(CMD_CURVE, curve);
          const summary = frame();
          assert.ok(summary.instances > 100);
        }
      }
    }
  }
  x.frame();
  assert.ok(state()[3] === 5000);

  // Additive passthrough in AR: environs stay additive but sky remains pure black.
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const arCounts = [];
  for (const env of [0, 1, 2, 3]) {
    setEnv(env);
    for (let i = 0; i < 4; i++) {
      x.input[abi.IN_TIME] = i / 90;
      const summary = frame();
      if (i === 3) arCounts.push(summary.instances);
    }
    assert.equal(x.env[abi.ENV_SKY_TOP], 0, `AR env ${env} keeps sky top black`);
    assert.equal(x.env[abi.ENV_SKY_HORIZON], 0, `AR env ${env} keeps horizon black`);
    assert.equal(x.env[abi.ENV_SKY_GROUND], 0, `AR env ${env} keeps ground black`);
    assert.equal(x.env[abi.ENV_SUN_COLOR], 0, `AR env ${env} keeps sun black`);
  }
  assert.ok(arCounts[1] > arCounts[0] + 20, 'AR starfield adds stars and rings over passthrough');
  assert.ok(arCounts[2] > arCounts[0] + 8, 'AR aurora adds ribbons over passthrough');
  assert.ok(arCounts[3] > arCounts[0] + 20, 'AR drive-in adds additive lights over passthrough');
  x.e.bxr_free(x.h);
});

test('controller touches and drags the floating scrub / curve / dimming sliders and environment orbs', async () => {
  const x = await bootExperience(wasmBytes);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const { state, command } = cinemaHelpers(x);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const frame = () => { x.frame(); return validateFrame(x, limits); };
  // Park both hands out of the way, then settle.
  setController(x, 0, [0.95, 1.25, -0.35], [0.95, 1.25, -2.0]);
  setController(x, 1, [-0.95, 1.25, -0.35], [-0.95, 1.25, -2.0]);
  frame();
  frame();
  assert.equal(state()[10], 0xffffffff);
  let events = 0;

  // ── Curve slider: middle track at x=0, reachable at y=1.04, z=-1.22. ──
  const thumb = [0.15, 1.045, -1.13];
  const aim = [0.15, 1.045, -2.0];
  setController(x, 1, thumb, aim, { trigger: false });
  frame();
  setController(x, 1, thumb, aim, { trigger: true });
  frame();
  let s = state();
  assert.equal(s[10], 1, 'curve slider is the active control');
  assert.ok(s[3] > 4000 && s[3] < 4300, `touching the right side of the curve track raises curve, saw ${s[3]}`);
  const afterPress = s[3];
  events += x.out[abi.OUT_EVENTS];
  // Drag left along the track while holding the trigger.
  const left = [-0.12, 1.045, -1.13];
  setController(x, 1, left, [-0.12, 1.045, -2.0], { trigger: true });
  frame();
  s = state();
  assert.equal(s[10], 1, 'curve slider stays active during drag');
  assert.ok(s[3] < 1500, `dragging left bends the screen flat, saw ${s[3]} from ${afterPress}`);
  events += x.out[abi.OUT_EVENTS];
  // Release ends the drag.
  setController(x, 1, left, [-0.12, 1.045, -2.0], { trigger: false });
  frame();
  assert.equal(state()[10], 0xffffffff, 'release clears active control');
  assert.ok(events > 0, 'touch and drag emit interaction events');

  // ── Dimming slider: right track at x=+0.54. ──
  const dimPos = [0.54, 1.045, -1.13];
  setController(x, 1, dimPos, [0.54, 1.045, -2.0], { trigger: true });
  frame();
  assert.equal(state()[10], 2, 'dimming slider is active');
  let amb = state()[5];
  assert.ok(Math.abs(amb - 500) < 40, `centre of dimming track is ~0.5, saw ${amb}`);
  setController(x, 1, [0.72, 1.045, -1.13], [0.72, 1.045, -2.0], { trigger: true });
  frame();
  assert.ok(state()[5] > 850, `dragging right raises ambient glow, saw ${state()[5]}`);
  setController(x, 1, [0.72, 1.045, -1.13], [0.72, 1.045, -2.0], { trigger: false });
  frame();

  // ── Scrub slider: left track at x=-0.54. ──
  const scrubPos = [-0.425, 1.045, -1.13];
  setController(x, 1, scrubPos, [-0.425, 1.045, -2.0], { trigger: true });
  frame();
  assert.equal(state()[10], 0, 'scrub slider is active');
  const scrub = state()[14];
  assert.ok(scrub > 720 && scrub < 770, `scrub orb lands near 75% timeline, saw ${scrub}`);
  setController(x, 1, [-0.425, 1.045, -1.13], [-0.425, 1.045, -2.0], { trigger: false });
  frame();

  // ── Environment orbs: row below the sliders, third orb selects Crimson Aurora. ──
  const orb = [0.09, 0.855, -1.13];
  setController(x, 1, orb, [0.09, 0.855, -2.0], { trigger: true });
  frame();
  assert.equal(state()[1], 2, 'touching env orb 3 selects Crimson Aurora');
  setController(x, 1, orb, [0.09, 0.855, -2.0], { trigger: false });
  frame();
  // Select Midnight Drive-In with the fourth orb.
  const orb4 = [0.27, 0.855, -1.13];
  setController(x, 1, orb4, [0.27, 0.855, -2.0], { trigger: true });
  frame();
  assert.equal(state()[1], 3, 'touching env orb 4 selects Midnight Drive-In');
  setController(x, 1, orb4, [0.27, 0.855, -2.0], { trigger: false });
  frame();

  // ── Aim-ray press from a distance also grabs a slider (controller pointing at curve track). ──
  command(CMD_CURVE, 10);
  setController(x, 1, [0.1, 1.25, -0.3], [0.12, 1.045, -1.22], { trigger: true });
  frame();
  assert.equal(state()[10], 1, 'aim ray lands on curve slider');
  assert.ok(state()[3] > 3800, `ray hit on right of curve track raises curve, saw ${state()[3]}`);
  setController(x, 1, [0.1, 1.25, -0.3], [0.12, 1.045, -1.22], { trigger: false });
  frame();
  assert.equal(state()[10], 0xffffffff);
  validateFrame(x, limits);
  x.e.bxr_free(x.h);
});

test('bare-hand pinch touches the floating theater controls through the tracked 25-joint hand path', async () => {
  const x = await bootExperience(wasmBytes);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const { state, command } = cinemaHelpers(x);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const frame = () => { x.frame(); return validateFrame(x, limits); };
  // Right controller parked away; left hand is a real tracked 25-joint hand, open at rest.
  setController(x, 1, [0.95, 1.25, -0.35], [0.95, 1.25, -2.0]);
  for (let i = 0; i < 3; i++) {
    setBarePinchHand(x, 0, [-0.95, 1.3, -0.45], false);
    x.input[abi.IN_TIME] = i / 90;
    frame();
  }
  frame();

  // Hover the open hand over the curve slider's right side, then pinch.
  const p1 = [0.14, 1.045, -1.14];
  for (let i = 3; i < 5; i++) {
    setBarePinchHand(x, 0, p1, false);
    x.input[abi.IN_TIME] = i / 90;
    frame();
  }
  for (let i = 5; i < 15; i++) {
    setBarePinchHand(x, 0, p1, true);
    x.input[abi.IN_TIME] = i / 90;
    frame();
  }
  let s = state();
  assert.ok(s[3] > 2500, `bare-hand pinch should drag curve slider toward the right, saw ${s[3]}`);
  assert.equal(s[10], 1, 'bare-hand pinch marks curve slider active');

  // Drag the pinched bare hand along the track toward the left.
  const p2 = [-0.10, 1.045, -1.14];
  for (let i = 15; i < 23; i++) {
    setBarePinchHand(x, 0, p2, true);
    x.input[abi.IN_TIME] = i / 90;
    frame();
  }
  s = state();
  assert.ok(s[3] < 1600, `bare-hand drag left flattens the screen, saw ${s[3]}`);

  // Open the hand to release, move it over the second environment orb, and pinch to select Starfield Dome.
  for (let i = 23; i < 31; i++) {
    setBarePinchHand(x, 0, p2, false);
    x.input[abi.IN_TIME] = i / 90;
    frame();
  }
  for (let i = 31; i < 34; i++) {
    setBarePinchHand(x, 0, [-0.09, 0.855, -1.12], false);
    x.input[abi.IN_TIME] = i / 90;
    frame();
  }
  for (let i = 34; i < 44; i++) {
    setBarePinchHand(x, 0, [-0.09, 0.855, -1.12], true);
    x.input[abi.IN_TIME] = i / 90;
    frame();
  }
  assert.equal(state()[1], 1, 'bare-hand pinch on env orb 2 selects Starfield Dome');
  validateFrame(x, limits);
  x.e.bxr_free(x.h);
});
