// Verifies Aura Beat Grid, the Blood XR 120 Hz spatial step-sequencer and hand-drum instrument:
// builds the standalone Blood 0.0.26 package to wasm, checks the bxr.abi v1 contract, steps
// simulated XREAL Aura frames with bare hands and desktop pointers, and checks the default groove,
// playhead timing, BPM clamping, step toggles with debounce, AR/VR environments, renderer geometry
// and zero wasm memory growth during warm frames.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-beats.mjs');
const wasmPath = resolve(root, 'dist/aura-beats.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-beats.wasm');

// Mirrors the layout constants in xr-engine/beats/beats.blood for aiming hands and pointers.
const GRID_D = 1.02;
const GRID_Y = -0.05;
const PAD_DX = 0.175;
const PAD_DY = 0.14;
const CURVE = 0.16;
const HALF_W = 3.5 * PAD_DX;

// beats_state word indices.
const S = {
  playing: 0, bpm: 1, step: 2, kick: 3, snare: 4, hat: 5, lead: 6, trig: 7,
};

const EYE = [0, 1.6, 0];
const FAR_L = [-0.8, 0.9, -0.5];
const FAR_R = [0.8, 0.9, -0.5];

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
  headPos = EYE,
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

/** Poses a tracked bare hand with 25 plausible joints so the tracker reports a live pinch point. */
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
  set(0, 0.0, -0.085, 0.015);
  set(11, 0.0, -0.005, -0.010);
  set(6, 0.028, -0.020, -0.006);
  set(21, -0.028, -0.028, -0.004);
  set(4, -0.012, 0.0, 0.0);
  set(9, 0.012, 0.0, 0.0);
  for (let j = 0; j < 25; j++) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    for (let k = 0; k < 8; k++) x.input[at + k] = joints[j][k];
  }
}

function clearHands(x) {
  for (const hand of [0, 1]) {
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
    const n = x.e.beats_state(x.h, at, 16);
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, 8));
    return { n, words };
  };
}

/** World position of a pad on the curved grid for a head at EYE looking along -Z. */
function padPoint(track, step) {
  const x = (step - 3.5) * PAD_DX;
  const u = x / HALF_W;
  const depth = GRID_D - CURVE * u * u;
  return [
    EYE[0] + x,
    EYE[1] + GRID_Y + (1.5 - track) * PAD_DY,
    EYE[2] - depth,
  ];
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

test('build script compiles Aura Beat Grid to valid wasm and publishes site/xr/aura-beats.wasm', () => {
  assert.match(buildOutput, /Aura Beat Grid XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-beats.wasm');
  assert.ok(existsSync(wasmPath), 'dist/aura-beats.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-beats.wasm should exist');
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-beats.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes);
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free',
    'beats_state', 'beats_toggle', 'beats_set_bpm', 'beats_set_playing',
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

test('boots with the default groove, exposes masks/triggers and clamps BPM and toggles', async () => {
  const x = await Experience.load(wasmBytes);
  const readState = makeStateReader(x);
  const first = readState();
  const st = first.words;
  assert.equal(first.n, 8, 'beats_state should fill 8 words');
  assert.equal(st[S.playing], 1);
  assert.equal(st[S.bpm], 124);
  assert.equal(st[S.step], 0);
  assert.equal(st[S.kick], 0x55, 'kick default: steps 0, 2, 4, 6');
  assert.equal(st[S.snare], 0x44, 'snare default: steps 2, 6');
  assert.equal(st[S.hat], 0xaa, 'hat default: offbeat steps 1, 3, 5, 7');
  assert.equal(st[S.lead], 0xa9, 'lead default: steps 0, 3, 5, 7');
  assert.equal(st[S.trig], 0b1001, 'step 0 triggers kick and synth lead');

  // BPM is clamped to 60..180.
  x.e.beats_set_bpm(x.h, 0);
  assert.equal(readState().words[S.bpm], 60);
  x.e.beats_set_bpm(x.h, 999);
  assert.equal(readState().words[S.bpm], 180);
  x.e.beats_set_bpm(x.h, 137);
  assert.equal(readState().words[S.bpm], 137);

  // Toggling a pad flips exactly its bit; out-of-range indices are ignored.
  x.e.beats_toggle(x.h, 0, 1);
  assert.equal(readState().words[S.kick], 0x57);
  x.e.beats_toggle(x.h, 0, 1);
  assert.equal(readState().words[S.kick], 0x55);
  x.e.beats_toggle(x.h, 1, 0);
  assert.equal(readState().words[S.snare], 0x45);
  assert.equal(readState().words[S.trig], 0b1011, 'toggling step 0 updates the active trigger mask');
  x.e.beats_toggle(x.h, 1, 0);
  x.e.beats_toggle(x.h, 4, 0);
  x.e.beats_toggle(x.h, 0, 8);
  assert.deepEqual(readState().words.slice(3, 8), [0x55, 0x44, 0xaa, 0xa9, 0b1001]);

  // Stopping the transport holds the step and clears the active trigger mask.
  x.e.beats_set_playing(x.h, 0);
  assert.equal(readState().words[S.playing], 0);
  assert.equal(readState().words[S.trig], 0);
  x.e.beats_set_playing(x.h, 1);
  assert.equal(readState().words[S.playing], 1);
  assert.equal(readState().words[S.trig], 0b1001);
  x.free();
});

test('playhead advances eighth-note steps at BPM, pauses, resumes and wraps across 8 steps', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const counts = { events: 0, sounds: 0, haptics: 0 };

  const step = (frame) => {
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    validateFrame(x, limits);
    readEvents(x, counts);
  };

  let frame = 0;
  x.e.beats_set_bpm(x.h, 120);
  // Stopped transport stays on step 0 for as long as we like.
  x.e.beats_set_playing(x.h, 0);
  for (let i = 0; i < 60; i++) step(frame++);
  assert.equal(readState().words[S.step], 0, 'stopped transport should not advance');
  assert.equal(readState().words[S.trig], 0);

  // At 120 BPM each eighth-note step is 0.25 s = 30 frames at 120 Hz.
  x.e.beats_set_playing(x.h, 1);
  for (let i = 0; i < 29; i++) step(frame++);
  assert.equal(readState().words[S.step], 0, 'step should still be 0 just before 30 frames');
  for (let i = 0; i < 2; i++) step(frame++);
  assert.equal(readState().words[S.step], 1, 'step 1 should arrive at 0.25 s');
  assert.equal(readState().words[S.trig], 0b0100, 'step 1 carries the offbeat hi-hat');

  for (let i = 0; i < 90; i++) step(frame++);
  assert.equal(readState().words[S.step], 4, 'four steps in one second at 120 BPM');
  assert.equal(readState().words[S.trig], 0b0001, 'step 4 carries the kick');

  // Finish the 8-step bar (240 frames total) and wrap cleanly to step 0.
  for (let i = 0; i < 120; i++) step(frame++);
  assert.equal(readState().words[S.step], 0, 'after 8 eighth notes the playhead wraps to step 0');
  assert.equal(readState().words[S.trig], 0b1001);

  // Headset menu freezes the sequencer while frames still tick for the host.
  x.input[abi.IN_MENU_OPEN] = 1;
  const frozen = readState().words[S.step];
  for (let i = 0; i < 40; i++) step(frame++);
  assert.equal(readState().words[S.step], frozen, 'menu pause freezes the playhead');
  x.input[abi.IN_MENU_OPEN] = 0;

  // Faster BPM advances proportionally faster; 180 BPM is 3 steps per second.
  x.e.beats_set_bpm(x.h, 180);
  const baseStep = readState().words[S.step];
  let advanced = 0;
  let prev = baseStep;
  for (let i = 0; i < 120; i++) {
    step(frame++);
    const now = readState().words[S.step];
    if (now !== prev) {
      advanced += (now - prev + 8) % 8;
      prev = now;
    }
  }
  assert.ok(advanced >= 5 && advanced <= 7, `180 BPM should advance about 6 steps in 1 s, got ${advanced}`);

  assert.ok(counts.sounds >= 8, 'triggered steps should emit note sounds');
  assert.ok(counts.events >= counts.sounds);
  x.free();
});

test('bare-hand pokes toggle pads with debounce and luminous pulses; holding does not re-trigger', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  const counts = { events: 0, sounds: 0, haptics: 0 };
  let frame = 0;
  const tick = (left, right = FAR_R) => {
    if (left) setTrackedHand(x, 0, left); else clearHands(x);
    if (right) setTrackedHand(x, 1, right);
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    frame++;
    const summary = validateFrame(x, limits);
    readEvents(x, counts);
    return summary;
  };

  // Fresh boot: kick step 7 is off (0x55 has bit 7 clear).
  assert.equal((readState().words[S.kick] >> 7) & 1, 0);
  const target = padPoint(0, 7);

  // Touch and hold the pad for 0.5 s: exactly one toggle despite passing the debounce window.
  for (let i = 0; i < 60; i++) tick(target);
  let st = readState().words;
  assert.equal((st[S.kick] >> 7) & 1, 1, 'holding a bare hand on a pad toggles it on exactly once');
  assert.equal(st[S.kick], 0xd5);
  assert.ok(counts.haptics >= 1, 'hand poke should buzz the hand');
  assert.ok(counts.sounds >= 1, 'hand poke should play a pad click');

  // Move away for 10 frames, then touch again: toggles back off.
  for (let i = 0; i < 10; i++) tick(FAR_L, FAR_R);
  for (let i = 0; i < 4; i++) tick(target);
  st = readState().words;
  assert.equal((st[S.kick] >> 7) & 1, 0, 'leaving and touching the pad again toggles it off');
  assert.equal(st[S.kick], 0x55);

  // A second hand toggles a different track; both hands can work at once.
  const snareTarget = padPoint(1, 1); // snare step 1 default off
  const hatTarget = padPoint(2, 0);   // hat step 0 default off
  for (let i = 0; i < 4; i++) tick(hatTarget, snareTarget);
  st = readState().words;
  assert.equal((st[S.hat] >> 0) & 1, 1, 'left hand toggles hi-hat step 0');
  assert.equal((st[S.snare] >> 1) & 1, 1, 'right hand toggles snare step 1');

  // Debounce: sweep the left hand quickly straight to another pad without lifting to empty air.
  // Its cooldown / held pad prevents a double-fire from jitter; a fresh pad after settling toggles once.
  const leadTarget = padPoint(3, 1); // lead step 1 default off
  for (let i = 0; i < 50; i++) tick(hatTarget, FAR_R);
  for (let i = 0; i < 6; i++) tick(leadTarget, FAR_R);
  st = readState().words;
  assert.equal((st[S.lead] >> 1) & 1, 1, 'moving to a new pad after debounce toggles it once');
  x.free();
});

test('desktop pointer clicks toggle pads once per press and hovering does not', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });

  const f = 1 / Math.tan((70 * Math.PI) / 180 / 2);
  const wide = (16 / 10) / f;
  const high = 1 / f;
  const cursorFor = (track, step) => {
    const p = padPoint(track, step);
    const dx = p[0] - EYE[0];
    const dy = p[1] - EYE[1];
    const depth = EYE[2] - p[2];
    return [(dx / depth) / wide, (dy / depth) / high];
  };
  let frame = 0;
  const tick = (cursor, buttons) => {
    x.input[abi.IN_DESKTOP + abi.DESK_X] = cursor[0];
    x.input[abi.IN_DESKTOP + abi.DESK_Y] = cursor[1];
    x.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = buttons;
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    frame++;
    validateFrame(x, limits);
  };

  // Hi-hat step 4 is off in the default groove (0xaa); hover over it for 20 frames.
  const hat4 = cursorFor(2, 4);
  for (let i = 0; i < 20; i++) tick(hat4, 0);
  let st = readState().words;
  assert.equal((st[S.hat] >> 4) & 1, 0, 'hovering without pressing must not toggle');
  assert.equal(st[S.hat], 0xaa);

  // Click and hold for 20 frames: one toggle.
  for (let i = 0; i < 20; i++) tick(hat4, 1);
  st = readState().words;
  assert.equal((st[S.hat] >> 4) & 1, 1, 'pointer click toggles the pad on');
  assert.equal(st[S.hat], 0xba);

  // Release, then click again: toggles back off.
  for (let i = 0; i < 3; i++) tick(hat4, 0);
  for (let i = 0; i < 4; i++) tick(hat4, 1);
  st = readState().words;
  assert.equal((st[S.hat] >> 4) & 1, 0, 'second click toggles the pad off');
  assert.equal(st[S.hat], 0xaa);
  x.free();
});

test('AR keeps pure black passthrough while VR and flat show the glowing midnight grid', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  const arFrame = validateFrame(x, limits);
  assert.ok(x.out[abi.OUT_ENTITIES] >= 90, 'pools should be pre-allocated as hidden entities');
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
  const arState = readState().words;

  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.frame();
  const vrFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR preview should show a midnight sky top');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'VR preview should show a glowing horizon');
  assert.ok(x.env[abi.ENV_SKY_GROUND] > 0, 'VR preview should show a midnight ground');
  assert.ok(x.env[abi.ENV_FOG_END] > x.env[abi.ENV_FOG_START], 'VR preview should have depth fog');
  assert.ok(x.env[abi.ENV_LAMP_REACH] > 0);
  assert.equal(readState().words[S.step], arState[S.step], 'both modes draw the same step');
  const dressing = vrFrame.instances - arFrame.instances;
  assert.ok(dressing >= 8, `VR dressing should add grid, horizon, glows and motes, added ${dressing}`);
  assert.ok(vrFrame.draws > arFrame.draws, 'the midnight grid adds a draw');

  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  const vrAdd = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'additive VR preview still draws the midnight sky');
  assert.equal(vrAdd.draws, vrFrame.draws);
  assert.equal(vrAdd.instances, vrFrame.instances);

  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });
  x.frame();
  const flatFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0 && x.env[abi.ENV_SKY_HORIZON] > 0, 'flat preview should show the midnight sky');
  assert.ok(flatFrame.draws >= vrFrame.draws);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  const arAgain = validateFrame(x, limits);
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(arAgain.draws, arFrame.draws);
  assert.equal(arAgain.instances, arFrame.instances);
  x.free();
});

test('mesh and material sync hands a renderer valid curved-grid geometry and additive materials', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.frame();
  validateFrame(x, limits);
  const meshCount = x.out[abi.OUT_MESH_COUNT];
  const materialCount = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(meshCount >= 5, `expected pad, glow, ring, curved panel and grid meshes, got ${meshCount}`);
  assert.ok(materialCount >= 4, `expected glow, halo, unlit and grid materials, got ${materialCount}`);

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
    if (shade === abi.SHADE_GRID) {
      assert.ok((flags & abi.MATF_BLEND) !== 0, 'midnight grid should use blended lines');
    }
    if (shade === abi.SHADE_UNLIT) {
      assert.ok((flags & abi.MATF_ADDITIVE) !== 0, 'rings and the curved panel should be additive');
      assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, 'additive holograms should not write depth');
    }
  }
  assert.ok(shades.has(abi.SHADE_GLOW), 'pads, playhead and pillars use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'rings and the curved panel use unlit shading');
  assert.ok(shades.has(abi.SHADE_GRID), 'the VR/flat floor uses the grid shader');
  assert.ok(additive >= 3, 'body, halo and ring/panel materials should be additive');
  x.e.blood_free(matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4);
  x.free();
});

test('warm frames with hand edits, triggers and high BPM grow wasm memory by zero pages', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.e.beats_set_bpm(x.h, 180);

  const counts = { events: 0, sounds: 0, haptics: 0 };
  let frame = 0;
  const tick = (left, right = FAR_R) => {
    if (left) setTrackedHand(x, 0, left); else clearHands(x);
    if (right) setTrackedHand(x, 1, right);
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    frame++;
    validateFrame(x, limits);
    readEvents(x, counts);
  };

  const padA = padPoint(0, 7);
  const padB = padPoint(3, 2);
  // Warm the world scratch, mesh sync, event queue and hand tracker paths first.
  for (let i = 0; i < 120; i++) tick(i % 60 < 10 ? padA : FAR_L);
  const pagesBefore = x.e.memory.buffer.byteLength / 65536;

  // 720 warm frames (6 s at 120 Hz) rolling through triggers, toggles and two hands.
  for (let i = 0; i < 720; i++) {
    const atPad = i % 70 < 8;
    const target = (Math.floor(i / 70) % 2) === 0 ? padA : padB;
    tick(atPad ? target : FAR_L, (i % 90 < 6) ? padB : FAR_R);
  }
  const pagesAfter = x.e.memory.buffer.byteLength / 65536;
  assert.equal(pagesAfter, pagesBefore, `warm frames grew wasm memory from ${pagesBefore} to ${pagesAfter} pages`);

  const st = readState().words;
  assert.equal(st[S.bpm], 180);
  assert.ok(counts.sounds >= 20, 'triggers and hand toggles should emit sound events');
  assert.ok(counts.haptics >= 1, 'hand toggles should emit haptic events');
  x.free();
});
