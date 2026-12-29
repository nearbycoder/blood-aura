// Verifies Aura Solar System Orrery, the Blood XR tabletop orrery: builds the standalone Blood
// 0.0.26 package to wasm, checks the bxr.abi v1 contract, steps simulated XREAL Aura frames with
// bare hands and desktop pointers, checks orbital motion, time-warp speed, two-hand scaling,
// selection with the prism reticle, pure-black AR additive space and zero warm-frame memory growth.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-solar.mjs');
const wasmPath = resolve(root, 'dist/aura-solar.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-solar.wasm');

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

/**
 * Poses a tracked bare hand with its pinch point at `pinch`. Wrist-to-middle-knuckle is 8.9 cm and
 * all five fingers are straight, so index curl is zero. When `pinched` the thumb tip sits 3 mm from
 * the index tip (a held pinch); otherwise the thumb is spread open and `Tracker` reports no pinch.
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
  const local = Array.from({ length: 25 }, () => [0, 0, 0]);
  local[0] = [0, 0, 0];
  // Thumb 0..4: straight chain from the wrist to its tip. The tip meets (or leaves) the index tip.
  const thumbTip = pinched ? [0.022, 0.145, 0.0] : [-0.020, 0.120, 0.0];
  for (let k = 1; k <= 4; k++) {
    const t = k / 4;
    local[k] = [thumbTip[0] * t, thumbTip[1] * t, thumbTip[2] * t];
  }
  // Index 5..9, middle 10..14, ring 15..19, little 20..24: all straight fingers along +Y.
  const fingers = [
    [0.025, 0.070], [0.0, 0.070], [-0.022, 0.068], [-0.040, 0.065],
  ];
  for (let f = 0; f < 4; f++) {
    const [fx, fy] = fingers[f];
    for (let k = 0; k < 5; k++) local[5 + f * 5 + k] = [fx, fy + k * 0.01875, 0.0];
  }
  const p0 = [
    (local[4][0] + local[9][0]) / 2,
    (local[4][1] + local[9][1]) / 2,
    (local[4][2] + local[9][2]) / 2,
  ];
  for (let j = 0; j < 25; j++) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    x.input[at] = pinch[0] + local[j][0] - p0[0];
    x.input[at + 1] = pinch[1] + local[j][1] - p0[1];
    x.input[at + 2] = pinch[2] + local[j][2] - p0[2];
    x.input[at + 3] = 0;
    x.input[at + 4] = 0;
    x.input[at + 5] = 0;
    x.input[at + 6] = 1;
    x.input[at + 7] = 0.009;
  }
}

function clearHands(x) {
  for (let hand = 0; hand < 2; hand++) {
    const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
    for (let k = 0; k < abi.HAND_STRIDE; k++) x.input[base + k] = 0;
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
    const n = x.e.solar_state(x.h, at, 16);
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, 16));
    return { n, words };
  };
}

const S = {
  selected: 0, speed: 1, scale: 2, simMs: 3, timeMs: 4, frames: 5, targetHz: 6,
  planets: 7, orbitRings: 8, saturnSegments: 9, stars: 10, entities: 11,
  pinchHands: 12, selectCount: 13, earthAngle: 14, selectFlash: 15,
};
const NO_PLANET = 0xffffffff;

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

const EYE = [0, 1.6, 0];
const ORRERY = [0, 1.25, -1.6];

function stepInput(x, time, dt = 1 / 120, head = EYE) {
  x.input[abi.IN_TIME] = time;
  x.input[abi.IN_DT] = dt;
  writeHead(x, head, 0);
}

test('build script compiles Aura Solar to valid wasm and publishes site/xr/aura-solar.wasm', () => {
  assert.match(buildOutput, /Aura Solar XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-solar.wasm');
  assert.ok(existsSync(wasmPath), 'dist/aura-solar.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-solar.wasm should exist');
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-solar.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes);
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free',
    'solar_state', 'solar_set_speed', 'solar_select',
  ]) {
    assert.ok(exports.includes(name), `wasm should export ${name}`);
  }
});

test('bxr_boot reports bxr.abi v1, VR+AR+hands wants and 120 Hz target', async () => {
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

test('120 Hz frames orbit the planets, pure black AR additive space, and speed pauses/fast-forwards', async () => {
  const x = await Experience.load(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(x.targetHz, 120);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  clearHands(x);
  let st = readState();
  assert.equal(st.n, 16, 'solar_state should fill 16 words');
  let w = st.words;
  assert.equal(w[S.selected], NO_PLANET);
  assert.equal(w[S.speed], 1000);
  assert.equal(w[S.scale], 1000);
  assert.equal(w[S.simMs], 0);
  assert.equal(w[S.timeMs], 0);
  assert.equal(w[S.targetHz], 120);
  assert.equal(w[S.planets], 8);
  assert.equal(w[S.orbitRings], 8);
  assert.equal(w[S.saturnSegments], 24);
  assert.equal(w[S.stars], 24);
  assert.ok(w[S.entities] >= 84, `pools should pre-allocate at least 84 entities, got ${w[S.entities]}`);
  assert.equal(w[S.frames], 0);

  // Warm up and verify boot geometry: 8 planets + 8 orbit rings + stars + segmented Saturn rings.
  x.frame();
  validateFrame(x, limits);
  assert.ok(x.out[abi.OUT_ENTITIES] >= 80, 'all pools should be pre-allocated as hidden entities');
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

  // One second at 1x: orbital simulation clock advances at 120 Hz, Earth's phase advances.
  for (let frame = 0; frame < 119; frame++) {
    setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
    stepInput(x, (frame + 1) / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.frames], 120);
  assert.equal(w[S.timeMs], 999, '120 frames at 1/120 s is 999 ms of round time');
  assert.ok(w[S.simMs] >= 990 && w[S.simMs] <= 1000, `1x sim time should be ~1000 ms, got ${w[S.simMs]}`);
  const angle1 = w[S.earthAngle];
  assert.ok(angle1 > 0, 'Earth should have advanced around the Sun');

  // 0x pauses the orbital clock while wall time keeps running.
  x.e.solar_set_speed(x.h, 0);
  assert.equal(readState().words[S.speed], 0);
  let frozen = readState().words;
  for (let frame = 0; frame < 60; frame++) {
    stepInput(x, (120 + frame) / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.speed], 0);
  assert.equal(w[S.simMs], frozen[S.simMs], '0x speed freezes the orbital clock');
  assert.equal(w[S.earthAngle], frozen[S.earthAngle]);
  assert.ok(w[S.timeMs] > frozen[S.timeMs], 'wall clock still advances while orbital time is paused');

  // 3x fast-forward: 0.5 s of wall time advances ~1.5 s of orbital simulation.
  x.e.solar_set_speed(x.h, 3000);
  assert.equal(readState().words[S.speed], 3000);
  const sim0 = readState().words[S.simMs];
  for (let frame = 0; frame < 60; frame++) {
    stepInput(x, (180 + frame) / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.speed], 3000);
  const gained = w[S.simMs] - sim0;
  assert.ok(gained >= 1480 && gained <= 1510, `3x should advance ~1500 ms of sim time, got ${gained}`);
  assert.ok(w[S.earthAngle] > angle1, 'Earth keeps moving faster under time warp');

  // Speed clamps to 5.0x.
  x.e.solar_set_speed(x.h, 99_999);
  assert.equal(readState().words[S.speed], 5000);

  // Headset menu pauses simulation and wall clock while frames still tick.
  x.input[abi.IN_MENU_OPEN] = 1;
  const paused = readState().words;
  for (let frame = 0; frame < 20; frame++) {
    x.input[abi.IN_MENU_OPEN] = 1;
    stepInput(x, (240 + frame) / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.simMs], paused[S.simMs], 'menu freezes orbital time');
  assert.equal(w[S.timeMs], paused[S.timeMs], 'menu freezes the wall clock');
  assert.equal(w[S.frames], paused[S.frames] + 20, 'frames still tick while menu is open');

  // Back to AR pure black after a VR pass.
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  stepInput(x, 300 / 120);
  x.frame();
  validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR preview should show a deep-space sky top');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'VR preview should show a deep-space horizon');
  x.free();
});

test('bare-hand pinch selects a planet with prism reticle; two-hand pinch scales; warp drag changes speed', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  const counts = { events: 0, sounds: 0, haptics: 0 };
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });

  // At t = 0 Earth (index 2) sits at phase pi on its 0.33 m orbit: (-0.33, 1.25, -1.6).
  const earthAt0 = [-0.33, 1.25, -1.6];
  let w = readState().words;
  assert.equal(w[S.selected], NO_PLANET);
  x.frame();
  validateFrame(x, limits);
  readEvents(x, counts);
  const baseInstances = validateFrame(x, limits).instances;

  // Open hand near Earth must not select it.
  for (let frame = 0; frame < 24; frame++) {
    setTrackedHand(x, 0, earthAt0, false);
    stepInput(x, frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.selected], NO_PLANET, 'an open hand near a planet must not select it');

  // Pinch near Earth: selects index 2, plays chime/haptic, shows the 3-entity prism reticle.
  for (let frame = 0; frame < 24; frame++) {
    setTrackedHand(x, 0, earthAt0, true);
    stepInput(x, (24 + frame) / 120);
    x.frame();
    validateFrame(x, limits);
    readEvents(x, counts);
  }
  w = readState().words;
  assert.equal(w[S.selected], 2, 'pinching near Earth should select planet index 2');
  assert.ok(w[S.selectCount] >= 1);
  assert.ok(w[S.selectFlash] > 0);
  assert.ok(counts.sounds >= 1, 'selection should emit a chime');
  assert.ok(counts.haptics >= 1, 'hand selection should buzz the hand');
  const selectedInstances = validateFrame(x, limits).instances;
  assert.ok(selectedInstances >= baseInstances + 3, 'prism reticle should add three visible instances');

  // Releasing and moving away keeps the selection latched.
  clearHands(x);
  for (let frame = 0; frame < 10; frame++) {
    stepInput(x, (48 + frame) / 120);
    x.frame();
    validateFrame(x, limits);
  }
  assert.equal(readState().words[S.selected], 2, 'selection should persist after releasing the pinch');

  // solar_select export selects by index and clears with an out-of-range index.
  x.e.solar_select(x.h, 5);
  w = readState().words;
  assert.equal(w[S.selected], 5);
  x.e.solar_select(x.h, 99);
  assert.equal(readState().words[S.selected], NO_PLANET);

  // Two-hand pinch scales the orrery purely from pinch distance: 0.24 m => 0.6x.
  let t = 60 / 120;
  for (let frame = 0; frame < 24; frame++) {
    setTrackedHand(x, 0, [-0.12, 1.75, -1.6], true);
    setTrackedHand(x, 1, [0.24 - 0.12, 1.75, -1.6], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.pinchHands], 2, 'two pinched hands should be counted');
  assert.ok(Math.abs(w[S.scale] - 600) <= 2, `expected ~600 milli scale, got ${w[S.scale]}`);

  // 0.80 m apart clamps to 2.0x; 0.10 m apart clamps to 0.5x.
  t += 24 / 120;
  for (let frame = 0; frame < 12; frame++) {
    setTrackedHand(x, 0, [-0.40, 1.75, -1.6], true);
    setTrackedHand(x, 1, [0.40, 1.75, -1.6], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.scale], 2000, 'scale should clamp at 2.0x');
  t += 12 / 120;
  for (let frame = 0; frame < 12; frame++) {
    setTrackedHand(x, 0, [-0.05, 1.75, -1.6], true);
    setTrackedHand(x, 1, [0.05, 1.75, -1.6], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.scale], 500, 'scale should clamp at 0.5x');

  // Release both hands and wait out tracker grace (0.35 s), then reset speed to 1.0x for the warp drag.
  clearHands(x);
  t += 12 / 120;
  for (let frame = 0; frame < 60; frame++) {
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  t += 57 / 120;
  x.e.solar_set_speed(x.h, 1000);
  assert.equal(readState().words[S.speed], 1000);

  // Single pinch well above the orrery plane (away from planets) begins a warp drag.
  const warpY = 1.75;
  const warpZ = -1.6;
  t += 10 / 120;
  for (let frame = 0; frame < 30; frame++) {
    setTrackedHand(x, 0, [-0.15, warpY, warpZ], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.pinchHands], 1);
  assert.equal(w[S.speed], 1000, 'holding a pinch still should keep the current speed');

  // Sliding the pinched hand +0.30 m raises 1.0x + 3.0x = 4.0x.
  t += 30 / 120;
  for (let frame = 0; frame < 8; frame++) {
    setTrackedHand(x, 0, [0.15, warpY, warpZ], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  assert.equal(readState().words[S.speed], 4000, 'moving the pinched hand right should fast-forward');
  const simBeforeWarp = readState().words[S.simMs];
  t += 8 / 120;
  for (let frame = 0; frame < 60; frame++) {
    setTrackedHand(x, 0, [0.15, warpY, warpZ], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  let afterWarp = readState().words;
  const warpGain = afterWarp[S.simMs] - simBeforeWarp;
  assert.ok(warpGain >= 1980 && warpGain <= 2010, `4x warp should advance ~2000 ms per 0.5 s, got ${warpGain}`);

  // +0.55 m from anchor clamps to 5.0x; -0.45 m clamps to 0.0x pause.
  t += 60 / 120;
  for (let frame = 0; frame < 6; frame++) {
    setTrackedHand(x, 0, [0.40, warpY, warpZ], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  assert.equal(readState().words[S.speed], 5000, 'warp drag should clamp at 5.0x');
  t += 6 / 120;
  for (let frame = 0; frame < 6; frame++) {
    setTrackedHand(x, 0, [-0.60, warpY, warpZ], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  w = readState().words;
  assert.equal(w[S.speed], 0, 'warp drag should clamp at 0.0x pause');
  const pausedSim = w[S.simMs];
  t += 6 / 120;
  for (let frame = 0; frame < 30; frame++) {
    setTrackedHand(x, 0, [-0.60, warpY, warpZ], true);
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  assert.equal(readState().words[S.simMs], pausedSim, '0x warp should freeze orbital motion');

  // Releasing the pinch keeps the last speed; solar_set_speed sets it explicitly.
  clearHands(x);
  t += 30 / 120;
  for (let frame = 0; frame < 12; frame++) {
    stepInput(x, t + frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  assert.equal(readState().words[S.speed], 0, '0x warp persists after release');
  x.e.solar_set_speed(x.h, 2500);
  assert.equal(readState().words[S.speed], 2500);
  x.free();
});

test('desktop pointer click selects a planet without hands', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });
  const f = 1 / Math.tan((70 * Math.PI) / 180 / 2);
  const aspect = 16 / 10;
  // Earth at t=0: (-0.33, 1.25, -1.6), relative to the eye at (0, 1.6, 0): (-0.33, -0.35, -1.6).
  const px = (-0.33 / 1.6) * f / aspect;
  const py = (-0.35 / 1.6) * f;
  for (let frame = 0; frame < 8; frame++) {
    x.input[abi.IN_DESKTOP + abi.DESK_X] = px;
    x.input[abi.IN_DESKTOP + abi.DESK_Y] = py;
    x.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = 1;
    stepInput(x, frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  assert.equal(readState().words[S.selected], 2, 'clicking Earth with the desktop cursor should select it');
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'flat preview shows the deep-space sky');
  const scale = readState().words[S.scale];
  assert.ok(scale >= 500 && scale <= 2000, `orrery scale should stay in range, got ${scale}`);
  x.free();
});

test('mesh and material sync hands a renderer valid geometry and additive materials', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  validateFrame(x, limits);
  const meshCount = x.out[abi.OUT_MESH_COUNT];
  const materialCount = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(meshCount >= 5, `expected sphere, halo, orbit ring, Saturn segment and reticle meshes, got ${meshCount}`);
  assert.ok(materialCount >= 3, `expected core glow, halo and additive ring materials, got ${materialCount}`);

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
  for (let m = 0; m < materialCount; m++) {
    const at = m * abi.MATERIAL_STRIDE;
    for (let k = 0; k < abi.MATERIAL_STRIDE; k++) {
      assert.ok(Number.isFinite(mats[at + k]), `material ${m} word ${k} should be finite`);
    }
    const shade = mats[at + abi.MAT_SHADE];
    const flags = mats[at + abi.MAT_FLAGS];
    shades.add(shade);
    if ((flags & abi.MATF_ADDITIVE) !== 0) additive++;
    if (shade === abi.SHADE_UNLIT) {
      assert.ok((flags & abi.MATF_ADDITIVE) !== 0, 'orbit rings, Saturn segments and reticle should be additive');
      assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, 'additive rings should not write depth');
      assert.ok((flags & abi.MATF_TWO_SIDED) !== 0, 'flat orbital rings and segments should be two-sided');
    }
  }
  assert.ok(shades.has(abi.SHADE_GLOW), 'Sun, planets and Moons use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'orbit rings, Saturn rings, hands and reticle use unlit shading');
  assert.ok(additive >= 3, 'every orrery material should be additive');
  x.e.blood_free(matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4);
  x.free();
});

test('zero WASM memory growth across warm frames with selection, scaling and time warp', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  clearHands(x);

  // Warm up allocator, meshes, materials and event queues first.
  for (let frame = 0; frame < 90; frame++) {
    stepInput(x, frame / 120);
    x.frame();
    validateFrame(x, limits);
  }
  const pagesAtWarm = x.e.memory.buffer.byteLength;
  let maxInstances = 0;
  let sawSelection = false;
  let sawScale = false;
  for (let frame = 0; frame < 480; frame++) {
    const t = (90 + frame) / 120;
    if (frame < 120) {
      // Pinch near Earth's current position, which is orbiting steadily.
      const angle = Math.PI + 0.316 * (t - 0.0);
      const ex = 0.33 * Math.cos(angle);
      const ez = -1.6 + 0.33 * Math.sin(angle);
      setTrackedHand(x, 0, [ex, 1.25, ez], frame % 80 < 60);
    } else if (frame < 260) {
      // Two-hand pinch sweeps the scale across its full range.
      const d = 0.08 + 0.34 * (0.5 + 0.5 * Math.sin(frame * 0.11));
      setTrackedHand(x, 0, [-d, 1.80, -1.6], true);
      setTrackedHand(x, 1, [d, 1.80, -1.6], true);
    } else {
      // Single-hand warp drag sweeps pause to 5x above the orrery.
      const hx = -0.4 + 0.8 * (0.5 + 0.5 * Math.sin(frame * 0.09));
      setTrackedHand(x, 0, [hx, 1.80, -1.6], true);
    }
    stepInput(x, t);
    x.frame();
    const summary = validateFrame(x, limits);
    if (summary.instances > maxInstances) maxInstances = summary.instances;
    const w = readState().words;
    if (w[S.selected] < 8) sawSelection = true;
    if (w[S.scale] !== 1000) sawScale = true;
    if (x.e.memory.buffer.byteLength !== pagesAtWarm) {
      assert.fail(`wasm memory grew from ${pagesAtWarm} to ${x.e.memory.buffer.byteLength} bytes on warm frame ${frame}`);
    }
  }
  assert.ok(sawSelection, 'warm loop should exercise planet selection');
  assert.ok(sawScale, 'warm loop should exercise two-hand scaling');
  assert.ok(maxInstances >= 80, `warm frames should draw the whole orrery, saw ${maxInstances}`);
  // Every AR frame stays on pure black passthrough.
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(x.env[abi.ENV_SKY_GROUND], 0);
  assert.equal(x.env[abi.ENV_SUN_COLOR], 0);
  assert.equal(x.e.memory.buffer.byteLength, pagesAtWarm, 'zero WASM memory growth across warm frames');
  x.free();
});
