// Verifies Aura Studio 3D, Blood Aura's 120 Hz additive-optics spatial voxel & CAD turntable
// sculptor: builds the standalone Blood 0.0.26 package to site/xr/aura-studio3d.wasm, boots it
// through BloodXrWasmSession, checks the bxr.abi v1 contract and studio_* exports, exercises the
// seeded cyber-arch + spire model, four neon swatches, symmetry mirror, pointer voxel placement and
// turntable orbit over 60 stepped frames, finite transforms and exact +0 linear memory page growth.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { gzipSync } from 'node:zlib';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { BloodXrWasmSession } from '../site/js/live-wasm-runner.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-studio3d.mjs');
const siteWasmPath = resolve(root, 'site/xr/aura-studio3d.wasm');

// Mirror `studio3d.blood` STATE_* / ACT_* words and geometry constants.
const ST = Object.freeze({
  SWATCH: 0,
  MIRROR: 1,
  ACTIVE: 2,
  PLACEMENTS: 3,
  REMOVALS: 4,
  CAPACITY: 5,
  TARGET_HZ: 6,
  FRAMES: 7,
  TIME_MS: 8,
  TURN_DEG: 9,
  SWATCH_HITS: 10,
  MIRROR_TOGGLES: 11,
  ORBIT_CLICKS: 12,
  SEEDED: 13,
  SWATCHES: 14,
  LAST_ACTION: 15,
});
const ACT = Object.freeze({ NONE: 0, PLACE: 1, REMOVE: 2, SWATCH: 3, MIRROR: 4, ORBIT: 5 });
const SEEDED_VOXELS = 38;
const PED_Y = -0.43;
const PED_D = 1.02;
const SWATCH_X = [-0.21, -0.07, 0.07, 0.21];
const MIRROR_X = 0.36;
const INSTANCE_TRANSFORM_WORDS = [0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11];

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

function loadSession(extra = {}) {
  return BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar',
    blend: 'additive',
    targetHz: 120,
    ...extra,
  });
}

function makeStateReader(session) {
  const at = session.e.blood_alloc(16 * 4, 16) >>> 0;
  return () => {
    const n = session.e.studio_state(session.h, at, 16);
    const words = Array.from(new Uint32Array(session.e.memory.buffer, at, 16));
    return { n, words };
  };
}

/** Desktop pointer coordinates whose ray (from the default eye) passes through a world point. */
const FOV = (70 * Math.PI) / 180;
const HALF_H = Math.tan(FOV / 2);
const HALF_W = 1.6 * HALF_H;
function pointerAt(x, y, z, eye = [0, 1.6, 0]) {
  const dx = x - eye[0];
  const dy = y - eye[1];
  const dz = z - eye[2];
  const ndcX = dx / -dz / HALF_W;
  const ndcY = dy / -dz / HALF_H;
  return { pointerX: (ndcX + 1) / 2, pointerY: (1 - ndcY) / 2 };
}
const swatchPointer = (i) => pointerAt(SWATCH_X[i], 1.6 + PED_Y, -PED_D);
const mirrorPointer = () => pointerAt(MIRROR_X, 1.6 + PED_Y, -PED_D);

function assertFiniteInstance(instance, label) {
  assert.equal(instance.position.length, 3, `${label}: position length`);
  assert.ok(instance.position.every(Number.isFinite), `${label}: non-finite position`);
  assert.equal(instance.rotation.length, 4, `${label}: rotation length`);
  assert.ok(instance.rotation.every(Number.isFinite), `${label}: non-finite rotation`);
  assert.equal(instance.scale.length, 3, `${label}: scale length`);
  assert.ok(instance.scale.every(Number.isFinite), `${label}: non-finite scale`);
  assert.ok(Number.isFinite(instance.param), `${label}: non-finite param`);
  assert.equal(instance.color.length, 4, `${label}: color length`);
  assert.ok(instance.color.every((v) => Number.isFinite(v) && v >= 0 && v <= 1), `${label}: bad color`);
  assert.equal(instance.colorBytes.length, 4, `${label}: colorBytes length`);
  assert.ok(
    instance.colorBytes.every((v) => Number.isInteger(v) && v >= 0 && v <= 255),
    `${label}: bad colorBytes`,
  );
}

function assertValidFrame(session, frame, label, pagesBefore) {
  assert.equal(frame.isBoot, false, `${label}: must be a stepped frame`);
  assert.ok(frame.draws > 0, `${label}: expected non-zero draws`);
  assert.equal(frame.drawCount, frame.draws, `${label}: drawCount mismatch`);
  assert.equal(frame.drawCalls.length, frame.draws, `${label}: drawCalls length`);
  assert.ok(frame.draws <= session.maxDraws, `${label}: draws exceed maxDraws`);
  assert.ok(frame.instanceCount > 0, `${label}: expected non-zero instances`);
  assert.equal(frame.instanceCount, frame.instances.length, `${label}: instances length`);
  assert.equal(frame.instanceCount, frame.reportedInstances, `${label}: reported instances not parsed`);
  assert.ok(frame.instanceCount <= session.maxInstances, `${label}: instances exceed maxInstances`);
  assert.ok(frame.triangles > 0, `${label}: expected non-zero triangles`);
  assert.ok(Number.isFinite(frame.elapsedUs) && frame.elapsedUs >= 0, `${label}: bad elapsedUs`);
  assert.ok(frame.elapsedUs < 50_000, `${label}: frame slower than 50 ms`);
  assert.equal(frame.memoryPages, pagesBefore, `${label}: memory pages grew`);
  assert.equal(frame.memoryGrowthPages, 0, `${label}: memoryGrowthPages not 0`);
  assert.equal(frame.frameGrowthPages, 0, `${label}: frameGrowthPages not 0`);
  assert.equal(frame.growthPages, 0, `${label}: growthPages not 0`);
  assert.equal(frame.zeroMemoryGrowth, true, `${label}: zeroMemoryGrowth false`);
  assert.equal(session.memoryPages, pagesBefore, `${label}: session memory pages grew`);
  assert.equal(session.memoryGrowthPages, 0, `${label}: session memoryGrowthPages not 0`);

  let covered = 0;
  for (const draw of frame.drawCalls) {
    assert.ok(Number.isInteger(draw.meshId) && draw.meshId >= 0 && draw.meshId < session.meshCount, `${label}: bad meshId`);
    assert.ok(
      Number.isInteger(draw.materialId) && draw.materialId >= 0 && draw.materialId < session.materialCount,
      `${label}: bad materialId`,
    );
    assert.ok(draw.count > 0, `${label}: empty draw`);
    assert.ok(draw.first + draw.count <= frame.reportedInstances, `${label}: draw range overflow`);
    for (let i = draw.first; i < draw.first + draw.count; i += 1) {
      const base = i * 12;
      const instance = frame.instances[i];
      assertFiniteInstance(instance, `${label} instance[${i}]`);
      for (const word of INSTANCE_TRANSFORM_WORDS) {
        assert.ok(
          Number.isFinite(session.inst[base + word]),
          `${label}: raw transform word ${word} of instance ${i} is non-finite`,
        );
      }
    }
    covered += draw.count;
  }
  assert.equal(covered, frame.instanceCount, `${label}: draw ranges must cover all instances once`);
}

test('Aura Studio 3D builds a real Blood 0.0.26 bxr.abi v1 WASM module', async () => {
  assert.deepEqual(Array.from(wasmBytes.slice(0, 4)), [0x00, 0x61, 0x73, 0x6d], 'wasm magic header');
  assert.ok(wasmBytes.length > 20_000, 'wasm payload should be substantial');
  const rawSize = statSync(siteWasmPath).size;
  const gzipSize = gzipSync(wasmBytes).length;
  assert.equal(rawSize, wasmBytes.length);
  assert.ok(gzipSize > 0 && gzipSize < rawSize, 'gzip size should be smaller than raw size');
  if (hasBloodCompiler) {
    assert.match(buildOutput, /Aura Studio 3D XR wasm/);
  }

  const session = await loadSession();
  try {
    assert.equal(session.disposed, false);
    assert.equal(session.abiVersion, 1);
    assert.equal(session.version, 1);
    assert.equal(session.config.abiVersion, 1);
    assert.equal(session.config.flags.version, 1);
    assert.deepEqual(Array.from(session.config.clearColor), [0, 0, 0, 1]);
    assert.equal(session.flags.additive, true);
    assert.equal(session.flags.additiveOptics, true);
    assert.equal(session.flags.ar, true);
    assert.equal(session.flags.vr, true);
    assert.equal(session.flags.hands, true);
    assert.equal(session.targetHz, 120);
    assert.equal(session.config.targetHz, 120);
    assert.equal(session.config.abiTargetHz, 120);
    assert.equal(session.cfgTargetHz, 120);
    assert.equal(session.maxInstances, 1024);
    assert.equal(session.maxDraws, 64);
    assert.equal(session.maxEvents, 128);
    assert.equal(
      session.wants,
      abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS,
      'wants VR + AR + bare hands',
    );

    assert.equal(session.meshCount, 9);
    assert.equal(session.materialCount, 4);
    assert.equal(session.meshes.length, session.meshCount);
    assert.equal(session.materials.length, session.materialCount);

    let totalVertices = 0;
    let totalIndices = 0;
    for (const mesh of session.meshes) {
      assert.ok(mesh.vertices instanceof Float32Array);
      assert.ok(mesh.indices instanceof Uint32Array);
      assert.equal(mesh.vertices.length, mesh.vertexCount * 8);
      assert.equal(mesh.indices.length, mesh.indexCount);
      assert.ok(mesh.vertexCount > 0 && mesh.indexCount > 0);
      assert.ok(mesh.bounds.min.every(Number.isFinite));
      assert.ok(mesh.bounds.max.every(Number.isFinite));
      assert.ok(mesh.bounds.radius >= 0);
      totalVertices += mesh.vertexCount;
      totalIndices += mesh.indexCount;
    }
    assert.ok(totalVertices > 100);
    assert.ok(totalIndices > 100);
    for (const material of session.materials) {
      assert.equal(typeof material.shade, 'number');
      assert.equal(material.color.length, 3);
      assert.equal(material.emissive.length, 3);
      assert.equal(material.params.length, 4);
    }

    assert.ok(session.bootFrame, 'boot frame should be captured');
    assert.ok(session.bootFrame.draws > 0, 'boot frame should emit draws');
    assert.ok(session.bootFrame.instanceCount > 0, 'boot frame should emit instances');
    assert.equal(session.bootFrame.instanceCount, session.bootFrame.reportedInstances);
    assert.ok(session.bootFrame.triangles > 0);

    // Pure #000000 transparent void in the additive AR boot.
    assert.equal(session.env[abi.ENV_EXPOSURE], 1);
    assert.equal(session.env[abi.ENV_SUN_COLOR], 0);
    assert.equal(session.env[abi.ENV_SKY_TOP], 0);
    assert.equal(session.env[abi.ENV_SKY_HORIZON], 0);
    assert.equal(session.env[abi.ENV_SKY_GROUND], 0);
    assert.equal(session.env[abi.ENV_FOG_START], 0);
    assert.equal(session.env[abi.ENV_FOG_END], 0);
    assert.equal(session.env[abi.ENV_LAMP_REACH], 0);
  } finally {
    session.dispose();
  }
});

test('seeded cyber-arch + spire, neon swatches, mirror symmetry and reset via studio_* exports', async () => {
  const session = await loadSession();
  try {
    const readState = makeStateReader(session);
    const state0 = readState();
    assert.equal(state0.n, 16);
    const w0 = state0.words;
    assert.equal(w0[ST.SWATCH], 1, 'opens on Prism Cyan');
    assert.equal(w0[ST.MIRROR], 0);
    assert.equal(w0[ST.ACTIVE], SEEDED_VOXELS);
    assert.equal(w0[ST.PLACEMENTS], 0);
    assert.equal(w0[ST.REMOVALS], 0);
    assert.equal(w0[ST.CAPACITY], 64);
    assert.equal(w0[ST.TARGET_HZ], 120);
    assert.ok(w0[ST.FRAMES] >= 1);
    assert.ok(w0[ST.TURN_DEG] >= 20 && w0[ST.TURN_DEG] <= 28, `opening turntable angle ${w0[ST.TURN_DEG]}°`);
    assert.equal(w0[ST.SWATCH_HITS], 0);
    assert.equal(w0[ST.MIRROR_TOGGLES], 0);
    assert.equal(w0[ST.ORBIT_CLICKS], 0);
    assert.equal(w0[ST.SEEDED], SEEDED_VOXELS);
    assert.equal(w0[ST.SWATCHES], 4);
    assert.equal(w0[ST.LAST_ACTION], ACT.NONE);

    session.e.studio_set_swatch(session.h, 3);
    assert.equal(readState().words[ST.SWATCH], 3);
    session.e.studio_set_swatch(session.h, 99);
    assert.equal(readState().words[ST.SWATCH], 3, 'invalid swatch index is ignored');

    session.e.studio_toggle_mirror(session.h);
    let s = readState().words;
    assert.equal(s[ST.MIRROR], 1);
    assert.equal(s[ST.MIRROR_TOGGLES], 1);
    assert.equal(s[ST.LAST_ACTION], ACT.MIRROR);

    // Mirror-on placement at +2,1,0 must pair with -2,1,0.
    assert.equal(session.e.studio_place(session.h, 2, 1, 0), ACT.PLACE);
    s = readState().words;
    assert.equal(s[ST.ACTIVE], SEEDED_VOXELS + 2);
    assert.equal(s[ST.PLACEMENTS], 2);
    assert.equal(s[ST.LAST_ACTION], ACT.PLACE);

    // Toggling the same cell removes both mirrored voxels.
    assert.equal(session.e.studio_place(session.h, 2, 1, 0), ACT.REMOVE);
    s = readState().words;
    assert.equal(s[ST.ACTIVE], SEEDED_VOXELS);
    assert.equal(s[ST.REMOVALS], 2);
    assert.equal(s[ST.LAST_ACTION], ACT.REMOVE);

    session.e.studio_toggle_mirror(session.h);
    s = readState().words;
    assert.equal(s[ST.MIRROR], 0);
    assert.equal(s[ST.MIRROR_TOGGLES], 2);
    assert.equal(session.e.studio_place(session.h, 1, 0, 0), ACT.PLACE);
    s = readState().words;
    assert.equal(s[ST.ACTIVE], SEEDED_VOXELS + 1);
    assert.equal(s[ST.PLACEMENTS], 3);
    assert.equal(session.e.studio_place(session.h, 9, 0, 0), ACT.NONE, 'out-of-grid cell rejected');
    assert.equal(readState().words[ST.ACTIVE], SEEDED_VOXELS + 1);

    session.e.studio_reset(session.h);
    s = readState().words;
    assert.equal(s[ST.ACTIVE], SEEDED_VOXELS);
    assert.equal(s[ST.PLACEMENTS], 0);
    assert.equal(s[ST.REMOVALS], 0);
    assert.equal(s[ST.LAST_ACTION], ACT.NONE);
    assert.ok(s[ST.TURN_DEG] >= 20 && s[ST.TURN_DEG] <= 28, 'reset restores opening turntable angle');
    assert.equal(s[ST.SWATCH], 3, 'reset keeps the selected material swatch');
  } finally {
    session.dispose();
  }
});

test('120 Hz interactive 60-frame stepping: pointer voxel clicks, swatches, mirror, orbit, finite transforms and +0 page growth', async () => {
  const session = await loadSession();
  try {
    const readState = makeStateReader(session);
    assert.equal(session.abiVersion, 1);
    assert.equal(session.targetHz, 120);
    assert.equal(session.flags.additiveOptics, true);
    assert.equal(session.clearColor[0], 0);
    assert.equal(session.clearColor[1], 0);
    assert.equal(session.clearColor[2], 0);

    // Warm up with pointer movement in flat desktop mode.
    for (let i = 0; i < 4; i += 1) {
      session.stepFrame({
        dt: 1 / 120,
        timeSec: i / 120,
        pointerX: 0.5,
        pointerY: 0.5,
        pointerDown: false,
        mode: 'flat',
      });
    }

    const pagesBefore = session.memoryPages;
    const beforeState = readState().words;
    const angleBefore = beforeState[ST.TURN_DEG];
    const swatch0 = swatchPointer(0);
    const swatch3 = swatchPointer(3);
    const mirror = mirrorPointer();

    let midFrame = null;
    let finalFrame = null;
    let angleAfterOrbitClick = 0;
    let angleAfterDrag = 0;
    for (let i = 0; i < 60; i += 1) {
      let pointerX = 0.5;
      let pointerY = 0.5;
      let pointerDown = false;

      if (i === 2) { pointerX = swatch0.pointerX; pointerY = swatch0.pointerY; pointerDown = true; }
      else if (i === 3) { pointerX = swatch0.pointerX; pointerY = swatch0.pointerY; }
      else if (i === 6) { pointerX = swatch3.pointerX; pointerY = swatch3.pointerY; pointerDown = true; }
      else if (i === 7) { pointerX = swatch3.pointerX; pointerY = swatch3.pointerY; }
      else if (i === 10) { pointerX = mirror.pointerX; pointerY = mirror.pointerY; pointerDown = true; }
      else if (i === 11) { pointerX = mirror.pointerX; pointerY = mirror.pointerY; }
      else if (i === 14) { pointerDown = true; }
      else if (i === 15) { pointerDown = false; }
      else if (i === 18) { pointerDown = true; }
      else if (i === 19) { pointerDown = false; }
      else if (i === 22) { pointerX = 0.05; pointerY = 0.05; pointerDown = true; }
      else if (i === 23) { pointerX = 0.11; pointerY = 0.05; pointerDown = true; }
      else if (i === 24) { pointerX = 0.11; pointerY = 0.05; pointerDown = false; }

      const frame = session.stepFrame({
        dt: 1 / 120,
        timeSec: (i + 5) / 120,
        pointerX,
        pointerY,
        pointerDown,
        mode: 'flat',
      });
      assertValidFrame(session, frame, `frame ${i}`, pagesBefore);

      const w = readState().words;
      if (i === 3) {
        assert.equal(w[ST.SWATCH], 0, 'pointer click selected Crimson swatch');
        assert.equal(w[ST.SWATCH_HITS], 1);
        assert.equal(w[ST.LAST_ACTION], ACT.SWATCH);
      } else if (i === 7) {
        assert.equal(w[ST.SWATCH], 3, 'pointer click selected Violet swatch');
        assert.equal(w[ST.SWATCH_HITS], 2);
      } else if (i === 11) {
        assert.equal(w[ST.MIRROR], 1, 'pointer click enabled symmetry mirror');
        assert.equal(w[ST.MIRROR_TOGGLES], 1);
        assert.equal(w[ST.LAST_ACTION], ACT.MIRROR);
      } else if (i === 15) {
        assert.equal(w[ST.ACTIVE], SEEDED_VOXELS - 1, 'centre click removed a spire voxel');
        assert.equal(w[ST.REMOVALS], 1);
        assert.equal(w[ST.LAST_ACTION], ACT.REMOVE);
      } else if (i === 19) {
        assert.equal(w[ST.ACTIVE], SEEDED_VOXELS, 'second centre click placed the voxel back');
        assert.equal(w[ST.PLACEMENTS], 1);
        assert.equal(w[ST.LAST_ACTION], ACT.PLACE);
      } else if (i === 22) {
        assert.equal(w[ST.ORBIT_CLICKS], 1, 'corner click orbited the turntable');
        assert.equal(w[ST.LAST_ACTION], ACT.ORBIT);
        assert.ok(w[ST.TURN_DEG] !== angleBefore, 'turntable angle stepped');
        angleAfterOrbitClick = w[ST.TURN_DEG];
        midFrame = frame;
      } else if (i === 23) {
        assert.equal(w[ST.ORBIT_CLICKS], 1, 'pointer drag does not re-trigger a rising click');
        angleAfterDrag = w[ST.TURN_DEG];
      }
      finalFrame = frame;
    }

    assert.ok(midFrame && finalFrame);
    const endState = readState().words;
    assert.equal(endState[ST.SWATCH], 3);
    assert.equal(endState[ST.MIRROR], 1);
    assert.equal(endState[ST.ACTIVE], SEEDED_VOXELS);
    assert.equal(endState[ST.PLACEMENTS], 1);
    assert.equal(endState[ST.REMOVALS], 1);
    assert.equal(endState[ST.SWATCH_HITS], 2);
    assert.equal(endState[ST.MIRROR_TOGGLES], 1);
    assert.equal(endState[ST.ORBIT_CLICKS], 1);
    assert.equal(endState[ST.LAST_ACTION], ACT.ORBIT);
    assert.equal(endState[ST.TARGET_HZ], 120);
    assert.ok(endState[ST.FRAMES] >= 65, 'boot + warmup + 60 measured frames counted');
    assert.ok(endState[ST.TIME_MS] > 400, 'simulated clock advanced');
    assert.ok(angleAfterOrbitClick !== angleBefore, 'orbit click rotated the turntable');
    assert.ok(angleAfterDrag !== angleAfterOrbitClick, 'pointer drag rotated the turntable further');
    assert.equal(endState[ST.TURN_DEG], angleAfterDrag, 'drag angle remains at end of stepping');
    assert.equal(session.memoryPages, pagesBefore, 'exact +0 pages across 60 interactive frames');
    assert.equal(session.memoryGrowthPages, 0);
    assert.equal(session.zeroMemoryGrowth, true);
    assert.equal(finalFrame.memoryGrowthPages, 0);
  } finally {
    session.dispose();
  }
});
