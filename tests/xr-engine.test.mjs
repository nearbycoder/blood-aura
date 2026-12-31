// Verifies the Blood Aura Blood XR stage: builds the real Blood 0.0.28 package to wasm, checks the
// bxr.abi v1 boot contract, steps simulated XREAL Aura frames and exercises live scene commands.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';
import { buildTestWorld } from './world-fixture.mjs';

function publishedPlayer() {
  return ['host/core.js', 'dist/menu.wasm', 'blood-aura.wasm'].map(file => {
    const url = new URL(`../site/xr/${file}`, import.meta.url);
    const stat = statSync(url, { bigint: true, throwIfNoEntry: false });
    return [file, stat?.ino, stat?.mtimeNs];
  });
}

let root, buildOutput, wasmBytes, wasmPath, siteWasmPath, previousPlayer;
before(t => {
  previousPlayer = publishedPlayer();
  ({ root, buildOutput, wasmBytes, wasmPath, siteWasmPath } = buildTestWorld(t, 'xr'));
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

function setupInput(x, { mode = abi.MODE_AR, blend = abi.BLEND_ADDITIVE, headPos = [0, 1.6, 0], yaw = 0 } = {}) {
  x.input.fill(0);
  x.input[abi.IN_DT] = 1 / 120;
  x.input[abi.IN_TIME] = 0;
  x.input[abi.IN_VIEW_COUNT] = 1;
  x.input[abi.IN_MODE] = mode;
  x.input[abi.IN_DEVICE] = abi.DEVICE_ANDROID_XR;
  x.input[abi.IN_REFRESH_HZ] = 120;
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
  // Second eye has its own slightly offset view, matching XREAL Aura's dual micro-OLED layout.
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

test('compiling the stage leaves the published player untouched for concurrent readers', () => {
  assert.deepEqual(publishedPlayer(), previousPlayer);
});

test('build script compiles xr-engine to valid wasm and publishes site/xr assets', () => {
  assert.match(buildOutput, /Blood Aura XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(existsSync(wasmPath), 'dist/blood-aura.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/blood-aura.wasm should exist');
  assert.ok(existsSync(resolve(root, 'site/xr/host/core.js')), 'Blood XR host JS modules should be copied');
  assert.ok(existsSync(resolve(root, 'site/xr/host/abi.js')));
  const menu = readFileSync(resolve(root, 'site/xr/dist/menu.wasm'));
  assert.ok(WebAssembly.validate(menu), 'the headset menu must be compiled with the stage');
  // The font atlas is a static site asset, independent of the generated host.
  assert.ok(existsSync(new URL('../site/xr/assets/font/atlas.png', import.meta.url)));
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/blood-aura.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(wasmPath), wasmBytes);
});

test('bxr_boot reports bxr.abi v1, XREAL Aura wants, and 120 Hz target', async () => {
  const { e, h, cfg } = await inspectBoot(wasmBytes);
  assert.ok(typeof h === 'bigint' && h !== 0n, 'bxr_boot should return a handle');
  assert.equal(cfg[abi.CFG_VERSION], abi.VERSION);
  assert.equal(cfg[abi.CFG_VERSION], 1);
  const wants = cfg[abi.CFG_WANTS];
  assert.ok((wants & abi.WANT_AR) !== 0, 'stage should request AR passthrough additive optics');
  assert.ok((wants & abi.WANT_HANDS) !== 0, 'stage should request bare-hand tracking');
  assert.ok((wants & abi.WANT_VR) !== 0, 'stage should also support VR preview');
  assert.ok((wants & abi.WANT_ANCHORS) !== 0, 'stage should request room anchors');
  assert.equal(cfg[abi.CFG_TARGET_HZ], 120);
  assert.ok(cfg[abi.CFG_MAX_INSTANCES] >= 1024);
  assert.ok(cfg[abi.CFG_MAX_DRAWS] >= 32);
  e.bxr_free(h);
});

test('steps 60 frames with simulated head pose and hand input producing valid draw buffers', async () => {
  const x = await bootExperience(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS | abi.WANT_ANCHORS);
  assert.equal(x.targetHz, 120);
  const limits = {
    maxInstances: x.maxInstances,
    maxDraws: x.draws.length / abi.DRAW_STRIDE,
  };
  // Command Center slot 4 sits at +8 degrees on the panoramic arc.
  const panelTarget = [0.383, 1.48, -2.723];
  const handPos = [0.2, 1.45, -0.35];
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  setController(x, 1, handPos, panelTarget, { squeeze: false });
  setTrackedHand(x, 0, [-0.25, 1.4, -0.35], [0, 1.2, -1.2]);

  let sawEvents = 0;
  let maxSeenInstances = 0;
  for (let frame = 0; frame < 60; frame++) {
    const t = frame / 120;
    const yaw = Math.sin(frame * 0.06) * 0.14;
    const headPos = [Math.sin(frame * 0.03) * 0.025, 1.6 + Math.sin(frame * 0.05) * 0.008, 0];
    x.input[abi.IN_TIME] = t;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, headPos, yaw);
    // Right controller aims at the centre panel; squeeze-drag it for frames 18..34.
    const dragging = frame >= 18 && frame <= 34;
    const grabPos = [handPos[0] + (dragging ? (frame - 18) * 0.012 : 0), handPos[1], handPos[2]];
    setController(x, 1, grabPos, panelTarget, { squeeze: dragging });
    // Left tracked hand drifts a little, exercising 25/26-joint decoding without pinching.
    setTrackedHand(x, 0, [-0.25 - Math.sin(frame * 0.04) * 0.03, 1.4, -0.35], [0, 1.2, -1.2]);
    x.frame();
    const summary = validateFrame(x, limits);
    assert.ok(summary.instances <= x.maxInstances);
    assert.ok(x.out[abi.OUT_EVENTS] <= x.events.length / abi.EVENT_STRIDE);
    sawEvents += x.out[abi.OUT_EVENTS];
    maxSeenInstances = Math.max(maxSeenInstances, summary.instances);
  }
  assert.ok(maxSeenInstances >= 100, 'expected 8-panel Command Center pool, orb and pedestals');
  assert.ok(sawEvents > 0, 'pinch-grab should emit interaction sound/haptic events');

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
  assert.ok(copiedV.some((v) => Number.isFinite(v)));
  assert.ok(copiedI.length > 0);
  const matAt = x.e.blood_alloc(abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4, 16) >>> 0;
  x.e.bxr_copy_materials(x.h, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  const mats = new Float32Array(x.e.memory.buffer, matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE);
  assert.ok(Number.isFinite(mats[abi.MAT_SHADE]));
  x.e.bxr_free(x.h);
});

test('aura_command / aura_apply_command / bxr_tool switch modes and mutate the live scene', async () => {
  const x = await bootExperience(wasmBytes);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  setController(x, 0, [-0.2, 1.4, -0.3], [0, 1.4, -2]);
  setController(x, 1, [0.2, 1.4, -0.3], [0, 1.4, -2]);

  const alloc = (words) => x.e.blood_alloc(words * 4, 16) >>> 0;
  const statusAt = alloc(16);
  const status = () => {
    x.e.aura_state(x.h, statusAt, 16);
    return Array.from(new Uint32Array(x.e.memory.buffer, statusAt, 16));
  };
  const textCommand = (text) => {
    const bytes = new TextEncoder().encode(text);
    const p = alloc(Math.max(bytes.length, 1));
    new Uint8Array(x.e.memory.buffer, p, bytes.length).set(bytes);
    const code = x.e.aura_apply_command(x.h, p, bytes.length, statusAt, 16);
    return { code, status: Array.from(new Uint32Array(x.e.memory.buffer, statusAt, 16)) };
  };
  const tool = (name, args = []) => {
    const bytes = new TextEncoder().encode(name);
    const p = alloc(Math.max(bytes.length, 1));
    new Uint8Array(x.e.memory.buffer, p, bytes.length).set(bytes);
    const aAt = alloc(Math.max(args.length, 1));
    new Float32Array(x.e.memory.buffer, aAt, Math.max(args.length, 1)).set(args);
    const code = x.e.bxr_tool(x.h, p, bytes.length, aAt, args.length, statusAt, 16);
    return { code, status: Array.from(new Uint32Array(x.e.memory.buffer, statusAt, 16)) };
  };

  const expectedPanels = [8, 3, 6, 1, 8];
  const expectedCurve = [2400, 4200, 3000, 1200, 1800];
  const expectedDim = [2, 5, 4, 3, 1];
  const instanceCountByMode = [];
  for (let mode = 0; mode <= 4; mode++) {
    const code = x.e.aura_command(x.h, 0, mode, 0, 0, 0, 0); // OP_SET_MODE
    assert.equal(code, 0);
    const s = status();
    assert.equal(s[0], 1, 'ABI version word');
    assert.equal(s[1], mode, `mode ${mode}`);
    assert.equal(s[2], expectedPanels[mode], `open panels in mode ${mode}`);
    assert.equal(s[3], expectedCurve[mode], `curvature in mode ${mode}`);
    assert.equal(s[4], expectedDim[mode], `default dimming in mode ${mode}`);
    assert.equal(s[6], 0, 'voice starts idle');
    assert.equal(s[11], 120, 'target refresh telemetry');
    x.frame();
    const frame = validateFrame(x, { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE });
    instanceCountByMode.push(frame.instances);
  }
  assert.ok(instanceCountByMode[1] < instanceCountByMode[0], 'IMAX Cinema has fewer panels than Command Center');
  assert.ok(instanceCountByMode[3] < instanceCountByMode[0], 'Focus Pod has a single center-stage panel');

  // Back to Command Center and test dynamic mutations.
  assert.equal(x.e.aura_command(x.h, 0, 0, 0, 0, 0, 0), 0);
  assert.equal(x.e.aura_command(x.h, 1, 0, 0, 0, 0, 0), 0); // add panel
  assert.equal(status()[2], 9);
  assert.equal(x.e.aura_command(x.h, 2, 0xffffffff, 0, 0, 0, 0), 0); // close last
  assert.equal(status()[2], 8);
  assert.equal(x.e.aura_command(x.h, 3, 0, 0, 36, 0, 0), 0); // curvature 36 deg
  assert.equal(status()[3], 3600);
  assert.equal(x.e.aura_command(x.h, 4, 4, 0, 0, 0, 0), 0); // dimming 4
  assert.equal(status()[4], 4);
  assert.equal(x.e.aura_command(x.h, 5, 0x38bdf8, 0, 0, 0, 0), 0); // accent
  assert.equal(status()[5], 0x38bdf8);
  assert.equal(x.e.aura_command(x.h, 6, 3, 0, 0, 0, 0), 0); // voice speaking
  assert.equal(status()[6], 3);

  // Text command parser.
  let r = textCommand('mode imax_cinema');
  assert.equal(r.code, 0);
  assert.equal(r.status[1], 1);
  r = textCommand('curvature 33.5');
  assert.equal(r.code, 0);
  assert.equal(r.status[3], 3350);
  r = textCommand('dimming 5');
  assert.equal(r.code, 0);
  assert.equal(r.status[4], 5);
  r = textCommand('accent #FF7A45');
  assert.equal(r.code, 0);
  assert.equal(r.status[5], 0xff7a45);
  r = textCommand('voice listening');
  assert.equal(r.code, 0);
  assert.equal(r.status[6], 1);
  r = textCommand('open_panel');
  assert.equal(r.code, 0);
  assert.equal(r.status[2], 4);
  r = textCommand('close_panel 1');
  assert.equal(r.code, 0);
  assert.equal(r.status[2], 3);
  r = textCommand('mode spatial_sandbox');
  assert.equal(r.code, 0);
  assert.equal(r.status[1], 4);
  assert.equal(r.status[2], 8);
  assert.equal(textCommand('definitely_not_a_command').code, 1);

  // Tool call entrypoint.
  let t = tool('set_mode', [2]);
  assert.equal(t.code, 0);
  assert.equal(t.status[1], 2);
  t = tool('set_voice', [3]);
  assert.equal(t.code, 0);
  assert.equal(t.status[6], 3);
  t = tool('set_accent', [0x22ffb5]);
  assert.equal(t.code, 0);
  assert.equal(t.status[5], 0x22ffb5);
  t = tool('set_dimming', [1]);
  assert.equal(t.code, 0);
  assert.equal(t.status[4], 1);
  t = tool('open_panel', []);
  assert.equal(t.code, 0);
  assert.equal(t.status[2], 7);

  // AR passes through pure black; VR preview paints a midnight horizon; dimming dims it.
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(x.env[abi.ENV_SKY_GROUND], 0);
  assert.equal(x.env[abi.ENV_EXPOSURE], 1);

  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.e.aura_command(x.h, 4, 5, 0, 0, 0, 0); // dimming 5
  x.frame();
  const dimSky = x.env[abi.ENV_SKY_HORIZON];
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR preview should show midnight sky');
  assert.ok(dimSky > 0, 'VR preview should show glowing horizon');
  x.e.aura_command(x.h, 4, 0, 0, 0, 0, 0); // dimming 0
  x.frame();
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > dimSky, 'dimming should darken the VR horizon');
  x.e.bxr_free(x.h);
});

test('bare-hand / controller touch changes mode, cycles the voice orb, and orbits the workspace', async () => {
  const x = await bootExperience(wasmBytes);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const alloc = (words) => x.e.blood_alloc(words * 4, 16) >>> 0;
  const statusAt = alloc(16);
  const status = () => {
    x.e.aura_state(x.h, statusAt, 16);
    return Array.from(new Uint32Array(x.e.memory.buffer, statusAt, 16));
  };
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };

  setController(x, 0, [-0.3, 1.4, -0.3], [0, 1.4, -2]);
  setController(x, 1, [0.3, 1.4, -0.3], [0, 1.4, -2]);
  x.frame();
  validateFrame(x, limits);
  assert.equal(status()[1], 0);

  // Touch the centre mode pedestal (mode 2 = Hyper Gaming) physically with the right controller.
  const pedestal = [0, 0.72, -1.72];
  const touchPos = [pedestal[0], pedestal[1], pedestal[2] + 0.10];
  setController(x, 1, touchPos, [0, 0.72, -2.0], { trigger: false });
  x.frame();
  setController(x, 1, touchPos, [0, 0.72, -2.0], { trigger: true });
  x.frame();
  x.frame();
  assert.equal(status()[1], 2, 'touching the centre pedestal switches to Hyper Gaming');
  assert.equal(status()[2], 6);

  // Release trigger, then pinch the floating voice orb below the comfort cone.
  setController(x, 1, touchPos, [0, 0.72, -2.0], { trigger: false });
  x.frame();
  const orb = [0, 1.01, -1.12];
  setController(x, 1, [orb[0], orb[1], orb[2] + 0.12], [0, orb[1], -2.0], { trigger: false });
  x.frame();
  setController(x, 1, [orb[0], orb[1], orb[2] + 0.12], [0, orb[1], -2.0], { trigger: true });
  x.frame();
  x.frame();
  assert.equal(status()[6], 1, 'touching the voice orb cycles idle -> listening');
  validateFrame(x, limits);

  // Orbit the workspace by squeezing empty space and swiping sideways.
  setController(x, 1, [0.4, 1.2, -0.35], [0.4, 3.0, -0.35], { squeeze: false, trigger: false });
  x.frame();
  setController(x, 1, [0.4, 1.2, -0.35], [0.4, 3.0, -0.35], { squeeze: true });
  x.frame();
  setController(x, 1, [0.75, 1.2, -0.35], [0.75, 3.0, -0.35], { squeeze: true });
  x.frame();
  setController(x, 1, [0.75, 1.2, -0.35], [0.75, 3.0, -0.35], { squeeze: false });
  x.frame();
  const yawBits = status()[7];
  const yaw = new Float32Array(new Uint32Array([yawBits]).buffer)[0];
  assert.ok(Math.abs(yaw) > 0.05, 'swipe with squeeze should orbit the spatial workspace');

  // Recenter resets yaw and offsets.
  assert.equal(x.e.aura_command(x.h, 8, 0, 0, 0, 0, 0), 0);
  assert.equal(status()[7], 0);
  x.e.bxr_free(x.h);
});
