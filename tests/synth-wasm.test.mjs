// Verifies Aura Synth, the Blood XR 120 Hz 3D modular patch-cable spatial synthesizer, as a real
// compiled Blood 0.0.22 wasm world:
//   - tools/build-synth.mjs produces a valid `\0asm` module and publishes site/xr/aura-synth.wasm
//   - BloodXrWasmSession boots it at bxr.abi v1 with 120 Hz target, additive optics and black void
//   - 5 meshes / 5 additive materials / 122 entities / live draws and finite transforms
//   - pointer and bare-hand pinch interactions step patches, fire pulses, sounds and haptics
//   - 60 interactive frames and 720 soak frames grow wasm linear memory by exactly +0 pages
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { BloodXrWasmSession } from '../site/js/live-wasm-runner.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-synth.mjs');
const wasmPath = resolve(root, 'dist/aura-synth.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-synth.wasm');

// Mirrors the layout constants in xr-engine/synth/synth.blood for aiming pointers and hands.
const EYE = [0, 1.6, 0];
const RACK_Y = -0.03;
const RACK_D = 1.12;
const CURVE = 0.10;
const BAYS = 5;
const BAY_PITCH = 0.215;
const HALF_W = 2.5 * BAY_PITCH;
const FOV_Y = (70 * Math.PI) / 180;
const PROJ_F = 1 / Math.tan(FOV_Y / 2);
const ASPECT = 16 / 10;
const NO_BEAT = abi.NO_BEAT;
const RAW_TRANSFORM_WORDS = [0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11];

// synth_state word indices.
const S = {
  patch: 0, bay: 1, pulses: 2, step: 3, touches: 4, energy: 5, knobs: 6, harmonic: 7,
};

const bloodBin = process.env.BLOOD_BIN || resolve(homedir(), '.blood/bin/blood');
const hasBloodCompiler = !process.env.CI && existsSync(bloodBin);

let buildOutput = '';
let wasmBytes = null;

before(() => {
  if (hasBloodCompiler) {
    buildOutput = execFileSync(process.execPath, [buildScript], {
      cwd: root,
      encoding: 'utf8',
      env: { ...process.env, NO_COLOR: '1' },
    });
  }
  wasmBytes = readFileSync(siteWasmPath);
});

function bayX(bay) {
  return (bay - 2) * BAY_PITCH;
}

function curveDepth(x) {
  const u = x / HALF_W;
  return RACK_D - CURVE * u * u;
}

function bayWorldPoint(bay) {
  const x = bayX(bay);
  return [EYE[0] + x, EYE[1] + RACK_Y, EYE[2] - curveDepth(x)];
}

/** Normalized 0..1 page pointer that aims at one curved bay's centre. */
function pointerForBay(bay) {
  const p = bayWorldPoint(bay);
  const dx = p[0] - EYE[0];
  const dy = p[1] - EYE[1];
  const depth = EYE[2] - p[2];
  const ndcX = (dx / depth) * PROJ_F / ASPECT;
  const ndcY = (dy / depth) * PROJ_F;
  return [(ndcX + 1) / 2, (1 - ndcY) / 2];
}

function readState(session) {
  const n = session.e.synth_state(session.h, session.at.scratch, 8);
  assert.equal(n, 8, 'synth_state should fill 8 words');
  return Array.from(session.scratch.slice(0, 8));
}

function assertFiniteTransform(instance, label) {
  for (const [name, len] of [['position', 3], ['rotation', 4], ['scale', 3]]) {
    const v = instance[name];
    assert.ok(Array.isArray(v) && v.length === len, `${label}: ${name} shape`);
    assert.ok(v.every(Number.isFinite), `${label}: non-finite ${name} ${JSON.stringify(v)}`);
  }
  assert.ok(Number.isFinite(instance.param), `${label}: non-finite param`);
  assert.ok(
    Array.isArray(instance.color) && instance.color.length === 4
      && instance.color.every((v) => Number.isFinite(v) && v >= 0 && v <= 1),
    `${label}: invalid color ${JSON.stringify(instance.color)}`,
  );
}

function assertFrame(session, frame, label, { requireEvents = false } = {}) {
  assert.ok(frame && typeof frame === 'object', `${label}: missing frame`);
  assert.equal(frame.isBoot, false, `${label}: stepped frame should not be boot`);
  assert.ok(frame.draws > 0, `${label}: expected draws`);
  assert.ok(frame.draws <= session.maxDraws, `${label}: draws exceed maxDraws`);
  assert.equal(frame.drawCalls.length, frame.draws, `${label}: drawCalls length`);
  assert.ok(frame.instanceCount > 0, `${label}: expected instances`);
  assert.ok(frame.instanceCount <= session.maxInstances, `${label}: instances exceed maxInstances`);
  assert.equal(frame.instances.length, frame.instanceCount, `${label}: instances length`);
  assert.ok(frame.triangles > 0, `${label}: expected triangles`);
  if (requireEvents) assert.ok(frame.eventCount > 0, `${label}: expected events`);

  for (const draw of frame.drawCalls) {
    assert.ok(Number.isInteger(draw.meshId) && draw.meshId >= 0 && draw.meshId < session.meshCount,
      `${label}: draw mesh id ${draw.meshId} out of range`);
    assert.ok(Number.isInteger(draw.materialId) && draw.materialId >= 0 && draw.materialId < session.materialCount,
      `${label}: draw material id ${draw.materialId} out of range`);
    assert.ok(Number.isInteger(draw.first) && draw.first >= 0, `${label}: draw first`);
    assert.ok(Number.isInteger(draw.count) && draw.count > 0, `${label}: draw count`);
    assert.ok(draw.first + draw.count <= frame.reportedInstances, `${label}: draw range overflows instances`);
    for (let i = draw.first; i < draw.first + draw.count; i++) {
      const base = i * abi.INSTANCE_STRIDE;
      for (const k of RAW_TRANSFORM_WORDS) {
        assert.ok(Number.isFinite(session.inst[base + k]),
          `${label}: raw instance ${i} word ${k} is not finite`);
      }
    }
  }
  for (let i = 0; i < frame.instances.length; i++) {
    assertFiniteTransform(frame.instances[i], `${label} instance[${i}]`);
  }

  assert.equal(frame.memoryGrowthPages, 0, `${label}: memory grew by ${frame.memoryGrowthPages} pages`);
  assert.equal(frame.frameGrowthPages, 0, `${label}: frame memory grew by ${frame.frameGrowthPages} pages`);
  assert.equal(frame.zeroMemoryGrowth, true, `${label}: zeroMemoryGrowth should hold`);
  assert.equal(frame.memoryPages, session.baselinePages, `${label}: pages changed`);
  return frame;
}

function assertPureBlackEnv(env, label) {
  assert.equal(env[abi.ENV_EXPOSURE], 1, `${label}: exposure should be 1`);
  for (const key of [
    abi.ENV_SUN_COLOR, abi.ENV_SUN_COLOR + 1, abi.ENV_SUN_COLOR + 2,
    abi.ENV_SKY_TOP, abi.ENV_SKY_TOP + 1, abi.ENV_SKY_TOP + 2,
    abi.ENV_SKY_HORIZON, abi.ENV_SKY_HORIZON + 1, abi.ENV_SKY_HORIZON + 2,
    abi.ENV_SKY_GROUND, abi.ENV_SKY_GROUND + 1, abi.ENV_SKY_GROUND + 2,
    abi.ENV_FOG_START, abi.ENV_FOG_END, abi.ENV_LAMP_REACH,
    abi.ENV_LAMP_COLOR, abi.ENV_LAMP_COLOR + 1, abi.ENV_LAMP_COLOR + 2,
  ]) {
    assert.equal(env[key], 0, `${label}: environment word ${key} should be pure black / zero`);
  }
}

function countEvents(frames) {
  const counts = { sounds: 0, haptics: 0, events: 0 };
  for (const frame of frames) {
    for (const ev of frame.eventRecords) {
      if (ev.kind === abi.EVENT_SOUND) counts.sounds++;
      else if (ev.kind === abi.EVENT_HAPTIC) counts.haptics++;
    }
    counts.events += frame.eventCount;
  }
  return counts;
}

/** Poses a tracked bare hand with 25 plausible joints so the tracker reports a live pinch point. */
function setTrackedHand(session, hand, pinch) {
  const x = session;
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
    for (let k = 0; k < 5; k++) {
      set(f * 5 + k, (f - 2) * 0.016, -0.085 + k * 0.020 + (f === 0 ? 0.01 : 0), k === 0 ? 0 : -0.008 * k);
    }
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

function clearHands(session) {
  for (const hand of [0, 1]) {
    const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
    for (let k = 0; k < abi.HAND_STRIDE; k++) session.input[base + k] = 0;
  }
}

function rawStepFrame(session, { timeSec, dt, hands = [null, null] }) {
  clearHands(session);
  if (hands[0]) setTrackedHand(session, 0, hands[0]);
  if (hands[1]) setTrackedHand(session, 1, hands[1]);
  session.input[abi.IN_TIME] = timeSec;
  session.input[abi.IN_DT] = dt;
  session.e.bxr_frame(
    session.h,
    session.at.input, session.size.input,
    session.at.out, session.size.out,
    session.at.inst, session.size.inst,
    session.at.draws, session.size.draws,
    session.at.events, session.size.events,
    session.at.env, session.size.env,
  );
  return session.out[abi.OUT_EVENTS] >>> 0;
}

test('build script compiles Aura Synth to valid \\0asm wasm and publishes site/xr/aura-synth.wasm', () => {
  if (hasBloodCompiler) {
    assert.match(buildOutput, /Aura Synth XR wasm/);
    assert.match(buildOutput, /uncompressed:/);
    assert.match(buildOutput, /gzipped:/);
    assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-synth.wasm');
    assert.ok(existsSync(wasmPath), 'dist/aura-synth.wasm should exist');
    assert.deepEqual(readFileSync(siteWasmPath), readFileSync(wasmPath), 'site copy should match dist');
  }
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-synth.wasm should exist');
  assert.ok(statSync(siteWasmPath).size > 20_000, 'wasm should not be empty');
  assert.deepEqual([...wasmBytes.subarray(0, 4)], [0x00, 0x61, 0x73, 0x6d], 'wasm must start with \\0asm');
  assert.ok(WebAssembly.validate(wasmBytes), 'site/xr/aura-synth.wasm must be valid WebAssembly');
  const names = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free',
    'synth_state', 'synth_trigger', 'synth_set_patch',
  ]) {
    assert.ok(names.includes(name), `wasm should export ${name}`);
  }
});

test('BloodXrWasmSession boots bxr.abi v1 at 120 Hz with meshes, additive materials, draws and black void', async () => {
  const session = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar', blend: 'additive', targetHz: 120,
  });
  try {
    assert.equal(session.config.abiVersion, 1);
    assert.equal(session.config.version, 1);
    assert.equal(session.config.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
    assert.equal(session.cfgTargetHz, 120);
    assert.equal(session.targetHz, 120);
    assert.equal(session.config.targetHz, 120);
    assert.ok(session.maxInstances >= 512, 'pool should hold hundreds of instances');
    assert.ok(session.maxDraws >= 16);
    assert.ok(session.maxEvents >= 32);
    assert.equal(session.clearColorHex, '#000000');
    assert.deepEqual(session.clearColor, [0, 0, 0, 1]);

    // 5 meshes, all with real finite geometry and triangle-list indices.
    assert.ok(session.meshCount >= 5, `expected at least 5 meshes, got ${session.meshCount}`);
    assert.equal(session.meshCount, 5);
    let totalVerts = 0;
    let totalIndices = 0;
    for (let id = 0; id < session.meshCount; id++) {
      const mesh = session.meshes[id];
      assert.ok(mesh.vertexCount > 0 && mesh.indexCount > 0, `mesh ${id} should carry geometry`);
      assert.equal(mesh.indexCount % 3, 0, `mesh ${id} should be a triangle list`);
      assert.equal(mesh.indices.length, mesh.indexCount);
      assert.equal(mesh.vertices.length, mesh.vertexCount * abi.VERTEX_STRIDE);
      assert.ok(mesh.vertices.every(Number.isFinite), `mesh ${id} vertices finite`);
      let maxIndex = 0;
      for (const index of mesh.indices) {
        assert.ok(index < mesh.vertexCount, `mesh ${id} index ${index} out of range`);
        if (index > maxIndex) maxIndex = index;
      }
      assert.ok(maxIndex > 0, `mesh ${id} should use more than one vertex`);
      assert.ok(mesh.bounds.center.every(Number.isFinite) && Number.isFinite(mesh.bounds.radius));
      totalVerts += mesh.vertexCount;
      totalIndices += mesh.indexCount;
    }
    assert.ok(totalVerts >= 300 && totalIndices >= 1000, 'meshes should have real geometry');

    // 5 materials, all finite, additive and depth-write-free, covering glow and unlit shading.
    assert.ok(session.materialCount >= 4, `expected at least 4 materials, got ${session.materialCount}`);
    assert.equal(session.materialCount, 5);
    const shades = new Set();
    for (const mat of session.materials) {
      assert.ok(Number.isFinite(mat.shade) && Number.isFinite(mat.flags));
      assert.ok(mat.color.every(Number.isFinite) && mat.emissive.every(Number.isFinite));
      assert.ok(mat.params.every(Number.isFinite));
      assert.equal(mat.additive, true, 'every synth material should be additive');
      assert.equal(mat.noDepthWrite, true, 'every synth material should skip depth writes');
      shades.add(mat.shade);
    }
    assert.ok(shades.has(abi.SHADE_GLOW), 'expected additive glow materials');
    assert.ok(shades.has(abi.SHADE_UNLIT), 'expected additive unlit ring material');

    // Boot frame is already populated: 122 pooled entities, 5 draws and 120 visible instances.
    assert.equal(session.bootFrame.meshCount, 5);
    assert.equal(session.bootFrame.materialCount, 5);
    assert.equal(session.bootFrame.entities, 122, 'expected 122 pre-allocated entities');
    assert.ok(session.bootFrame.draws > 0 && session.bootFrame.draws <= session.maxDraws);
    assert.ok(session.bootFrame.instanceCount >= 100, `expected pool instances, got ${session.bootFrame.instanceCount}`);
    assert.ok(session.bootFrame.triangles > 0);
    for (const instance of session.bootFrame.instances) {
      assertFiniteTransform(instance, 'boot instance');
    }
    assertPureBlackEnv(session.env, 'AR boot');
    assert.equal(session.baselinePages, session.memoryPages);
  } finally {
    session.dispose();
  }

  // An opaque VR boot still clears to pure #000000 because the world writes no sky.
  const vr = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'vr', blend: 'opaque', targetHz: 120,
  });
  try {
    assert.equal(vr.clearColorHex, '#000000');
    assert.deepEqual(vr.clearColor, [0, 0, 0, 1]);
    assertPureBlackEnv(vr.env, 'VR boot');
  } finally {
    vr.dispose();
  }
});

test('synth_state reports patches, pulses, step, energy, knob sum and harmonic index', async () => {
  const session = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar', blend: 'additive', targetHz: 120,
  });
  try {
    const initial = readState(session);
    assert.equal(initial[S.patch], 0);
    assert.equal(initial[S.bay], 0);
    assert.equal(initial[S.pulses], 0);
    assert.equal(initial[S.step], 0);
    assert.equal(initial[S.touches], 0);
    assert.equal(initial[S.energy], 0);
    assert.ok(initial[S.knobs] > 0 && initial[S.knobs] <= 1200, '12 knobs summed × 100');
    assert.equal(initial[S.harmonic], 1);

    session.e.synth_trigger(session.h, 3);
    const fired = readState(session);
    assert.equal(fired[S.patch], 1, 'trigger steps the patch');
    assert.equal(fired[S.bay], 3, 'trigger selects the touched bay');
    assert.equal(fired[S.pulses], 1);
    assert.equal(fired[S.touches], 1);
    assert.equal(fired[S.energy], 100, 'pulse envelope fires to 100');
    assert.equal(fired[S.harmonic], 7);

    // Out-of-range bay is ignored; patch selection clamps to 0..3.
    session.e.synth_trigger(session.h, 9);
    const ignored = readState(session);
    assert.equal(ignored[S.pulses], 1);
    assert.equal(ignored[S.touches], 1);
    session.e.synth_set_patch(session.h, 99);
    assert.equal(readState(session)[S.patch], 3);
    session.e.synth_set_patch(session.h, 2);
    assert.equal(readState(session)[S.patch], 2);
    session.e.synth_trigger(session.h, 0);
    const again = readState(session);
    assert.equal(again[S.bay], 0);
    assert.equal(again[S.pulses], 2);
    assert.equal(again[S.patch], 3);
    assert.equal(again[S.energy], 100);
  } finally {
    session.dispose();
  }
});

test('60 interactive pointer frames step patches, fire pulses, validate every transform and grow 0 pages', async () => {
  const session = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar', blend: 'additive', targetHz: 120,
  });
  try {
    const pagesBefore = session.memoryPages;
    assert.equal(pagesBefore, session.baselinePages);

    const frames = [];
    let frame = 0;
    const step = (bay, pointerDown, timeSec = frame / 120) => {
      const [pointerX, pointerY] = pointerForBay(bay);
      const out = session.stepFrame({
        dt: 1 / 120,
        timeSec,
        pointerX,
        pointerY,
        pointerDown,
        mode: 'ar',
        blend: 'additive',
        device: 'desktop',
      });
      const label = `pointer frame ${frame}`;
      assertFrame(session, out, label);
      frames.push(out);
      frame++;
      return out;
    };

    // 0..9: hover bay 1 (VCF) without pressing — must not trigger.
    for (let i = 0; i < 10; i++) step(1, false);
    let st = readState(session);
    assert.equal(st[S.touches], 0, 'hovering must not step patches');
    assert.equal(st[S.pulses], 0);
    assert.equal(st[S.patch], 0);

    // 10..24: click and hold bay 1 — triggers exactly once.
    for (let i = 0; i < 15; i++) step(1, true);
    st = readState(session);
    assert.equal(st[S.touches], 1, 'holding pointer triggers one bay interaction');
    assert.equal(st[S.pulses], 1);
    assert.equal(st[S.patch], 1);
    assert.equal(st[S.bay], 1);
    assert.ok(st[S.energy] > 0, 'pulse envelope should still be decaying after release check');

    // 25..29: release; clock advances a step around here.
    for (let i = 0; i < 5; i++) step(1, false);
    st = readState(session);
    assert.equal(st[S.touches], 1, 'release must not trigger');
    assert.ok(st[S.step] >= 1, 'patch clock should advance at 0.25 s (30 frames at 120 Hz)');

    // 30..44: click and hold bay 3 (ADSR) — triggers exactly once more.
    for (let i = 0; i < 15; i++) step(3, true);
    st = readState(session);
    assert.equal(st[S.touches], 2);
    assert.equal(st[S.pulses], 2);
    assert.equal(st[S.patch], 2);
    assert.equal(st[S.bay], 3);

    // 45..59: release; watch modulation and second clock pulse.
    for (let i = 0; i < 15; i++) step(3, false);
    assert.equal(frame, 60);
    st = readState(session);
    assert.equal(st[S.touches], 2);
    assert.equal(st[S.pulses], 2);
    assert.equal(st[S.patch], 2);
    assert.equal(st[S.bay], 3);
    assert.ok(st[S.step] >= 1 && st[S.step] <= 3, `expected 1..3 clock steps after 60 frames, got ${st[S.step]}`);
    assert.ok(st[S.knobs] > 0 && st[S.knobs] <= 1200, 'knobs animate with modulation');
    assert.ok(st[S.harmonic] >= 1 && st[S.harmonic] <= 16);

    const counts = countEvents(frames);
    assert.ok(counts.sounds >= 4, `expected pointer triggers + clock chimes, got ${counts.sounds} sounds`);

    // Exact +0 linear memory page growth over the full 60 interactive frames.
    assert.equal(session.memoryGrowthPages, 0);
    assert.equal(session.maxMemoryPages, pagesBefore);
    assert.equal(session.memoryPages, pagesBefore);
    assert.equal(session.e.memory.buffer.byteLength / 65536, pagesBefore);
    assert.equal(frames[frames.length - 1].frameGrowthPages, 0);
    assert.equal(frames[frames.length - 1].zeroMemoryGrowth, true);
  } finally {
    session.dispose();
  }
});

test('bare-hand pinch steps a bay with sound and haptic, finite transforms and 0 page growth', async () => {
  const session = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar', blend: 'additive', targetHz: 120,
  });
  try {
    // Prime all ABI input buffers (views, head, projection) with one normal stepped frame.
    const prime = session.stepFrame({
      dt: 1 / 120, timeSec: 0, pointerX: 0.5, pointerY: 0.5, pointerDown: false,
      mode: 'ar', blend: 'additive', device: 'android_xr',
    });
    assertFrame(session, prime, 'prime frame');
    const pagesBefore = session.e.memory.buffer.byteLength / 65536;
    assert.equal(pagesBefore, session.baselinePages);

    const pinch = bayWorldPoint(4);
    let sounds = 0;
    let haptics = 0;
    let frames = 0;
    for (let i = 0; i < 12; i++) {
      const events = rawStepFrame(session, { timeSec: (i + 1) / 120, dt: 1 / 120, hands: [pinch, null] });
      const draws = session.out[abi.OUT_DRAWS] >>> 0;
      const instances = session.out[abi.OUT_INSTANCES] >>> 0;
      assert.ok(draws > 0 && draws <= session.maxDraws, 'hand frame draws');
      assert.ok(instances > 0 && instances <= session.maxInstances, 'hand frame instances');
      assert.ok((session.out[abi.OUT_TRIANGLES] >>> 0) > 0, 'hand frame triangles');
      for (let n = 0; n < instances; n++) {
        const base = n * abi.INSTANCE_STRIDE;
        for (const k of RAW_TRANSFORM_WORDS) {
          assert.ok(Number.isFinite(session.inst[base + k]), `hand frame instance ${n} word ${k} finite`);
        }
      }
      for (let e = 0; e < events; e++) {
        const kind = session.events[e * abi.EVENT_STRIDE + abi.EV_KIND] >>> 0;
        if (kind === abi.EVENT_SOUND) sounds++;
        else if (kind === abi.EVENT_HAPTIC) haptics++;
      }
      frames++;
    }
    assert.equal(frames, 12);
    const st = readState(session);
    assert.equal(st[S.touches], 1, 'holding a bare-hand pinch on bay 4 steps exactly once');
    assert.equal(st[S.pulses], 1);
    assert.equal(st[S.patch], 1);
    assert.equal(st[S.bay], 4);
    assert.ok(st[S.energy] > 0, 'pulse energy should still be decaying');
    assert.ok(sounds >= 1, 'bare-hand bay trigger should emit a sound');
    assert.ok(haptics >= 1, 'bare-hand bay trigger should buzz the hand');
    assert.equal(session.e.memory.buffer.byteLength / 65536, pagesBefore, 'hand frames grew memory');

    // A normal session step still sees exact +0 growth.
    const after = session.stepFrame({
      dt: 1 / 120, timeSec: 1, pointerX: 0.5, pointerY: 0.5, pointerDown: false,
      mode: 'ar', blend: 'additive', device: 'android_xr',
    });
    assertFrame(session, after, 'post-hand frame');
    assert.equal(session.memoryGrowthPages, 0);
    assert.equal(session.e.memory.buffer.byteLength / 65536, pagesBefore);
  } finally {
    session.dispose();
  }
});

test('AR, VR and flat previews keep the pure black void while draws and instances stay live', async () => {
  const session = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar', blend: 'additive', targetHz: 120,
  });
  try {
    const pagesBefore = session.memoryPages;
    const modes = [
      ['ar', 'additive', abi.MODE_AR],
      ['vr', 'opaque', abi.MODE_VR],
      ['flat', 'opaque', abi.MODE_FLAT],
      ['ar', 'additive', abi.MODE_AR],
    ];
    let i = 0;
    for (const [mode, blend, modeId] of modes) {
      for (let k = 0; k < 5; k++) {
        const frame = session.stepFrame({
          dt: 1 / 120,
          timeSec: i / 120,
          pointerX: 0.5,
          pointerY: 0.5,
          pointerDown: false,
          mode,
          blend,
          device: modeId === abi.MODE_FLAT ? 'desktop' : 'android_xr',
        });
        assertFrame(session, frame, `${mode}/${blend} frame ${i}`);
        assert.equal(frame.mode, modeId);
        assertPureBlackEnv(session.env, `${mode}/${blend} frame ${i}`);
        assert.equal(session.clearColorHex, '#000000');
        i++;
      }
    }
    assert.equal(session.memoryGrowthPages, 0);
    assert.equal(session.memoryPages, pagesBefore);
  } finally {
    session.dispose();
  }
});

test('720 warm frames with pointer clicks, modulation and clock pulses grow wasm memory by exactly 0 pages', async () => {
  const session = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar', blend: 'additive', targetHz: 120,
  });
  try {
    let frame = 0;
    const step = (bay, pointerDown, mode = 'ar') => {
      const [pointerX, pointerY] = pointerForBay(bay);
      const out = session.stepFrame({
        dt: 1 / 120,
        timeSec: frame / 120,
        pointerX,
        pointerY,
        pointerDown,
        mode,
        blend: 'additive',
        device: 'desktop',
      });
      frame++;
      return out;
    };

    // Warm scratch, event queue, mesh/material paths and hand/pointer toggles.
    for (let i = 0; i < 120; i++) step(i % 5, i % 40 < 6);
    const pagesBefore = session.memoryPages;
    assert.equal(pagesBefore, session.baselinePages);
    assert.equal(session.memoryGrowthPages, 0);

    const frames = [];
    const startTouches = readState(session)[S.touches];
    for (let i = 0; i < 720; i++) {
      const bay = Math.floor(i / 60) % BAYS;
      const down = i % 45 < 6;
      const out = step(bay, down);
      assertFrame(session, out, `soak frame ${i}`);
      frames.push(out);
    }
    const pagesAfter = session.memoryPages;
    assert.equal(pagesAfter, pagesBefore, `warm frames grew wasm memory from ${pagesBefore} to ${pagesAfter} pages`);
    assert.equal(session.memoryGrowthPages, 0);
    assert.equal(session.maxMemoryPages, pagesBefore);
    assert.equal(session.e.memory.buffer.byteLength / 65536, pagesBefore);
    assert.equal(frames[frames.length - 1].frameGrowthPages, 0);

    const st = readState(session);
    assert.ok(st[S.touches] > startTouches, 'soak should include pointer interactions');
    assert.ok(st[S.pulses] > 0);
    assert.ok(st[S.step] >= 0 && st[S.step] < 16);
    assert.ok(st[S.harmonic] >= 1 && st[S.harmonic] <= 16);
    assert.ok(st[S.knobs] > 0 && st[S.knobs] <= 1200);
    const counts = countEvents(frames);
    assert.ok(counts.sounds >= 20, `expected chimes and triggers, got ${counts.sounds}`);
  } finally {
    session.dispose();
  }
});
