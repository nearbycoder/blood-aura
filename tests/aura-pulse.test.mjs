// Verifies Aura Pulse, the Blood XR mini-game: builds the standalone Blood 0.0.26 package to wasm,
// checks the bxr.abi v1 contract, steps simulated XREAL Aura frames with bare hands and desktop
// pointers, and checks scoring, combos, misses, pauses, reset and the AR/VR environment.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-pulse.mjs');
const wasmPath = resolve(root, 'dist/aura-pulse.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-pulse.wasm');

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
  // The second eye sits a little to the side, matching XREAL Aura's dual micro-OLED layout.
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
 * Poses a tracked bare hand with 25 plausible joints so `bxr.input.Tracker` sees a real pinched hand
 * centred on `pinch`: wrist-to-middle-knuckle is 8.4 cm and the thumb/index tips meet around `pinch`.
 */
function setTrackedHand(x, hand, pinch) {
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
  const joints = [];
  for (let j = 0; j < 25; j++) joints.push([pinch[0], pinch[1] - 0.05, pinch[2], 0, 0, 0, 1, 0.009]);
  const set = (j, dx, dy, dz) => {
    joints[j] = [pinch[0] + dx, pinch[1] + dy, pinch[2] + dz, 0, 0, 0, 1, 0.009];
  };
  for (let f = 0; f < 5; f++) {
    for (let k = 0; k < 5; k++) set(f * 5 + k, (f - 2) * 0.016, -0.085 + k * 0.020 + (f === 0 ? 0.01 : 0), k === 0 ? 0 : -0.008 * k);
  }
  set(0, 0.0, -0.085, 0.015);       // wrist
  set(11, 0.0, -0.005, -0.010);     // middle knuckle, 8.4 cm from the wrist
  set(6, 0.028, -0.020, -0.006);    // index knuckle
  set(21, -0.028, -0.028, -0.004);  // little knuckle
  set(4, -0.012, 0.0, 0.0);         // thumb tip
  set(9, 0.012, 0.0, 0.0);          // index tip, so the pinch point is `pinch`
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
    const n = x.e.pulse_state(x.h, at, 16);
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, 16));
    return { n, words };
  };
}

const S = {
  score: 0, combo: 1, wave: 2, hits: 3, misses: 4, mult: 5, best: 6, total: 7,
  activeOrbs: 8, waveSpawned: 9, timeMs: 10, comboStep: 11, particles: 12, targetHz: 13,
  frames: 14, waveCount: 15,
};

function stateWords(readState) {
  return readState().words;
}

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

// Opening-salvo targets, relative to the eye: the four orbs arrive at 0.18, 0.36, 0.54 and 0.72 s.
const EYE = [0, 1.6, 0];
const T0 = [-0.22, 1.72, -0.66]; // cyan, left hand
const T1 = [0.26, 1.66, -0.66];  // crimson, right hand
const T2 = [-0.30, 1.52, -0.66]; // cyan, left hand
const T3 = [0.20, 1.78, -0.66];  // crimson, right hand
const REST_L = [-0.34, 1.28, -0.52];
const REST_R = [0.34, 1.28, -0.52];
const FAR_L = [-0.8, 0.6, -0.2];
const FAR_R = [0.8, 0.6, -0.2];

function openingHands(frame) {
  if (frame <= 30) return [T0, T1];
  if (frame <= 52) return [T2, T1];
  if (frame <= 72) return [T2, T3];
  if (frame <= 92) return [REST_L, T3];
  return [FAR_L, FAR_R];
}

test('build script compiles Aura Pulse to valid wasm and publishes site/xr/aura-pulse.wasm', () => {
  assert.match(buildOutput, /Aura Pulse XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-pulse.wasm');
  assert.ok(existsSync(wasmPath), 'dist/aura-pulse.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-pulse.wasm should exist');
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-pulse.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes);
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of ['bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free', 'pulse_state', 'pulse_reset']) {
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

test('120 frames of bare-hand catches build a combo, miss resets it, and pulse_reset restarts play', async () => {
  const x = await Experience.load(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(x.targetHz, 120);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);

  // Fresh boot has four opening orbs in flight and zero score.
  let st = stateWords(readState);
  assert.equal(readState().n, 16, 'pulse_state should fill 16 words');
  assert.equal(st[S.score], 0);
  assert.equal(st[S.combo], 0);
  assert.equal(st[S.wave], 1);
  assert.equal(st[S.hits], 0);
  assert.equal(st[S.misses], 0);
  assert.equal(st[S.mult], 1);
  assert.equal(st[S.best], 0);
  assert.equal(st[S.activeOrbs], 4);
  assert.equal(st[S.waveSpawned], 4);
  assert.equal(st[S.timeMs], 0);
  assert.equal(st[S.targetHz], 120);
  assert.equal(st[S.frames], 0);
  assert.equal(st[S.particles], 0);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const counts = { events: 0, sounds: 0, haptics: 0 };
  let maxSeen = 0;
  let sawCombo4 = false;
  let sawMult2At3 = false;
  let frame70 = null;
  let frame100 = null;
  for (let frame = 0; frame < 120; frame++) {
    const [left, right] = openingHands(frame);
    setTrackedHand(x, 0, left);
    setTrackedHand(x, 1, right);
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    const summary = validateFrame(x, limits);
    maxSeen = Math.max(maxSeen, summary.instances);
    readEvents(x, counts);
    st = stateWords(readState);
    if (st[S.combo] === 3) {
      assert.equal(st[S.mult], 2, 'third consecutive hit should raise the multiplier to 2x');
      assert.equal(st[S.score], 400, 'three hits score 100 + 100 + 200');
      sawMult2At3 = true;
    }
    if (st[S.combo] === 4 && st[S.misses] === 0) {
      sawCombo4 = true;
      assert.equal(st[S.score], 600, 'fourth hit at 2x scores 200 more');
      assert.equal(st[S.best], 4);
    }
    if (frame === 70) frame70 = st;
    if (frame === 100) frame100 = st;
  }
  assert.ok(sawMult2At3, 'bare-hand catches should reach combo 3 and 2x');
  assert.ok(sawCombo4, 'bare-hand catches should reach combo 4 before the forced miss');
  assert.equal(frame70[S.hits], 3);
  assert.equal(frame70[S.combo], 3);
  assert.equal(frame70[S.mult], 2);
  assert.equal(frame70[S.score], 400);
  assert.equal(frame70[S.misses], 0);
  assert.equal(frame100[S.hits], 4);
  assert.equal(frame100[S.combo], 4);
  assert.equal(frame100[S.mult], 2);
  assert.equal(frame100[S.score], 600);
  assert.equal(frame100[S.misses], 0);
  assert.equal(frame100[S.best], 4);
  // After the hands move away, the next orb is missed and breaks the combo without touching the score.
  assert.equal(st[S.hits], 4);
  assert.equal(st[S.misses], 1);
  assert.equal(st[S.combo], 0);
  assert.equal(st[S.mult], 1);
  assert.equal(st[S.best], 4);
  assert.equal(st[S.score], 600);
  assert.equal(st[S.wave], 1);
  assert.equal(st[S.frames], 120);
  assert.equal(st[S.timeMs], 999, '120 frames at 1/120 s is 999 ms of simulated time');
  assert.ok(maxSeen >= 40, `expected particles and orbs to draw together, saw ${maxSeen}`);
  assert.ok(counts.sounds >= 4, 'catches should emit chime events');
  assert.ok(counts.haptics >= 4, 'hand catches should buzz the catching hand');
  assert.ok(counts.events > counts.sounds, 'events should include haptics alongside sounds');

  // pulse_reset clears score, combo, pools and relaunches the opening salvo.
  x.e.pulse_reset(x.h);
  st = stateWords(readState);
  assert.equal(st[S.score], 0);
  assert.equal(st[S.combo], 0);
  assert.equal(st[S.wave], 1);
  assert.equal(st[S.hits], 0);
  assert.equal(st[S.misses], 0);
  assert.equal(st[S.mult], 1);
  assert.equal(st[S.best], 0);
  assert.equal(st[S.total], 0);
  assert.equal(st[S.activeOrbs], 4);
  assert.equal(st[S.waveSpawned], 4);
  assert.equal(st[S.timeMs], 0);
  assert.equal(st[S.comboStep], 0);
  assert.equal(st[S.particles], 0);
  assert.equal(st[S.frames], 120, 'pulse_reset keeps the frame counter; only the round resets');

  // A second round plays from the top: 24 frames with hands at T0/T1 catches the first orb again.
  for (let frame = 0; frame < 24; frame++) {
    setTrackedHand(x, 0, T0);
    setTrackedHand(x, 1, T1);
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    validateFrame(x, limits);
  }
  st = stateWords(readState);
  assert.equal(st[S.hits], 1, 'opening salvo relaunches after reset');
  assert.equal(st[S.combo], 1);
  assert.equal(st[S.score], 100);
  assert.equal(st[S.best], 1);

  // Opening the headset menu pauses the round: time, orbs, score and inputs all hold.
  x.input[abi.IN_MENU_OPEN] = 1;
  const paused = stateWords(readState);
  for (let frame = 0; frame < 20; frame++) {
    setTrackedHand(x, 0, T0);
    setTrackedHand(x, 1, T1);
    x.input[abi.IN_TIME] = (24 + frame) / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    validateFrame(x, limits);
  }
  st = stateWords(readState);
  assert.equal(st[S.timeMs], paused[S.timeMs], 'menu pause freezes the round clock');
  assert.equal(st[S.hits], paused[S.hits]);
  assert.equal(st[S.misses], paused[S.misses]);
  assert.equal(st[S.score], paused[S.score]);
  assert.equal(st[S.activeOrbs], paused[S.activeOrbs]);
  assert.equal(st[S.frames], paused[S.frames] + 20, 'frames still tick for the host while paused');

  // Closing the menu resumes; the next crimson orb is waiting at T1 and completes a 2-combo.
  x.input[abi.IN_MENU_OPEN] = 0;
  for (let frame = 0; frame < 20; frame++) {
    setTrackedHand(x, 0, T0);
    setTrackedHand(x, 1, T1);
    x.input[abi.IN_TIME] = (44 + frame) / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    validateFrame(x, limits);
  }
  st = stateWords(readState);
  assert.equal(st[S.hits], 2, 'resuming after pause catches the waiting orb');
  assert.equal(st[S.combo], 2);
  assert.equal(st[S.score], 200);
  assert.equal(st[S.misses], 0);
  assert.ok(st[S.timeMs] > paused[S.timeMs]);
  x.free();
});

test('desktop pointer taps catch either colour while hovering without a tap does not', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });

  // Match the 70-degree / 16:10 projection used by writeHead so the cursor lands on the catch disc.
  const f = 1 / Math.tan((70 * Math.PI) / 180 / 2);
  const aspect = 16 / 10;
  const cursorFor = (tx, ty) => [(tx * f) / (aspect * 0.66), (ty * f) / 0.66];
  const aim = (frame) => {
    const t = frame / 120;
    let cursor = [0, 0];
    let tap = 0;
    if (t >= 0.08 && t < 0.20) {
      cursor = cursorFor(-0.22, 0.12);
      tap = 1;
    } else if (t >= 0.25 && t < 0.38) {
      cursor = cursorFor(0.26, 0.06);
      tap = 1;
    }
    x.input[abi.IN_DESKTOP + abi.DESK_X] = cursor[0];
    x.input[abi.IN_DESKTOP + abi.DESK_Y] = cursor[1];
    x.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = tap;
  };

  const counts = { events: 0, sounds: 0, haptics: 0 };
  let frame44 = null;
  let frame70 = null;
  let lastSummary = null;
  for (let frame = 0; frame < 120; frame++) {
    aim(frame);
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    lastSummary = validateFrame(x, limits);
    readEvents(x, counts);
    const st = stateWords(readState);
    if (frame === 44) frame44 = st;
    if (frame === 70) frame70 = st;
  }
  // Both opening orbs were tapped: cyan at T0 then crimson at T1, so a pointer catches any colour.
  assert.equal(frame44[S.hits], 2, 'cursor tap should catch the cyan then the crimson opening orb');
  assert.equal(frame44[S.score], 200);
  assert.equal(frame44[S.best], 2);
  assert.equal(frame44[S.misses], 0);
  assert.equal(frame70[S.hits], 2);
  assert.equal(frame70[S.score], 200);
  assert.ok(frame70[S.misses] >= 1, 'the untapped third orb should miss and reset the combo');
  assert.equal(frame70[S.combo], 0);
  assert.equal(frame70[S.mult], 1);
  const st = stateWords(readState);
  assert.equal(st[S.hits], 2);
  assert.equal(st[S.misses], 3, 'three untapped opening orbs miss within the first second');
  assert.equal(st[S.score], 200);
  assert.equal(st[S.best], 2);
  assert.equal(st[S.combo], 0);
  assert.ok(counts.sounds >= 2, 'pointer catches should emit chime events');
  assert.ok(lastSummary.draws >= 4, 'the pointer round should draw its pool groups');
  // Flat preview shows the midnight sky and grid, not passthrough black.
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0 && x.env[abi.ENV_SKY_HORIZON] > 0, 'flat preview should have a midnight sky');

  // Reset, then hover over the first cyan target without pressing: nothing is caught.
  x.e.pulse_reset(x.h);
  const hover = cursorFor(-0.22, 0.12);
  for (let frame = 0; frame < 60; frame++) {
    x.input[abi.IN_DESKTOP + abi.DESK_X] = hover[0];
    x.input[abi.IN_DESKTOP + abi.DESK_Y] = hover[1];
    x.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = 0;
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    validateFrame(x, limits);
  }
  const hovered = stateWords(readState);
  assert.equal(hovered[S.hits], 0, 'hovering without a tap must not catch orbs');
  assert.equal(hovered[S.score], 0);
  assert.equal(hovered[S.combo], 0);
  assert.ok(hovered[S.misses] >= 2, 'unanchored orbs pass by and count as misses');
  x.free();
});

test('AR keeps pure black passthrough while VR and flat show the glowing midnight grid', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.e.pulse_reset(x.h);
  x.frame();
  const arFrame = validateFrame(x, limits);
  assert.ok(x.out[abi.OUT_ENTITIES] >= 300, 'pools should be pre-allocated as hidden entities');
  assert.equal(x.env[abi.ENV_EXPOSURE], 1);
  for (const key of [abi.ENV_SUN_COLOR, abi.ENV_SUN_COLOR + 1, abi.ENV_SUN_COLOR + 2, abi.ENV_SKY_TOP, abi.ENV_SKY_TOP + 1, abi.ENV_SKY_TOP + 2, abi.ENV_SKY_HORIZON, abi.ENV_SKY_HORIZON + 1, abi.ENV_SKY_HORIZON + 2, abi.ENV_SKY_GROUND, abi.ENV_SKY_GROUND + 1, abi.ENV_SKY_GROUND + 2]) {
    assert.equal(x.env[key], 0, `AR environment word ${key} should be pure black`);
  }
  assert.equal(x.env[abi.ENV_FOG_START], 0);
  assert.equal(x.env[abi.ENV_FOG_END], 0);
  assert.equal(x.env[abi.ENV_LAMP_REACH], 0);
  const arState = stateWords(readState);

  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.e.pulse_reset(x.h);
  x.frame();
  const vrFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR preview should show a midnight sky top');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'VR preview should show a glowing horizon');
  assert.ok(x.env[abi.ENV_SKY_GROUND] > 0, 'VR preview should show a midnight ground');
  assert.ok(x.env[abi.ENV_FOG_END] > x.env[abi.ENV_FOG_START], 'VR preview should have depth fog');
  assert.ok(x.env[abi.ENV_LAMP_REACH] > 0);
  assert.equal(stateWords(readState)[S.activeOrbs], arState[S.activeOrbs], 'both modes draw the same opening orbs');
  const dressing = vrFrame.instances - arFrame.instances;
  assert.ok(dressing >= 8, `VR dressing should add grid, horizon, glows and visible motes, added ${dressing}`);
  assert.ok(vrFrame.draws > arFrame.draws, 'the midnight grid adds a draw');

  // Additive optics in a VR preview keep the midnight scene (black clears to the preview backdrop).
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  const vrAdd = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'additive VR preview still draws the midnight sky');
  assert.equal(vrAdd.draws, vrFrame.draws);
  assert.equal(vrAdd.instances, vrFrame.instances + 0);

  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });
  x.e.pulse_reset(x.h);
  x.frame();
  const flatFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0 && x.env[abi.ENV_SKY_HORIZON] > 0, 'flat preview should show the midnight sky');
  assert.ok(flatFrame.draws >= vrFrame.draws);

  // Switching back to AR hides the dressing again and returns the environment to pure black.
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.e.pulse_reset(x.h);
  x.frame();
  const arAgain = validateFrame(x, limits);
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(arAgain.draws, arFrame.draws);
  assert.equal(arAgain.instances, arFrame.instances);
  x.free();
});

test('mesh and material sync hands a renderer valid geometry and additive materials', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.frame();
  validateFrame(x, limits);
  const meshCount = x.out[abi.OUT_MESH_COUNT];
  const materialCount = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(meshCount >= 5, `expected sphere, halo, torus, arc and grid meshes, got ${meshCount}`);
  assert.ok(materialCount >= 4, `expected core, halo, ring and grid materials, got ${materialCount}`);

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
    for (let k = 0; k < abi.MATERIAL_STRIDE; k++) assert.ok(Number.isFinite(mats[at + k]), `material ${m} word ${k} should be finite`);
    const shade = mats[at + abi.MAT_SHADE];
    const flags = mats[at + abi.MAT_FLAGS];
    shades.add(shade);
    if ((flags & abi.MATF_ADDITIVE) !== 0) additive++;
    if (shade === abi.SHADE_GRID) {
      assert.ok((flags & abi.MATF_BLEND) !== 0, 'midnight grid should use blended lines');
    }
    if (shade === abi.SHADE_UNLIT) {
      assert.ok((flags & abi.MATF_ADDITIVE) !== 0, 'ring arcs and reticles should be additive');
      assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, 'additive rings should not write depth');
    }
  }
  assert.ok(shades.has(abi.SHADE_GLOW), 'orbs and halos use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'rings and HUD arcs use unlit shading');
  assert.ok(shades.has(abi.SHADE_GRID), 'the VR/flat floor uses the grid shader');
  assert.ok(additive >= 3, 'orb core, halo and ring materials should be additive');
  x.e.blood_free(matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4);
  x.free();
});
