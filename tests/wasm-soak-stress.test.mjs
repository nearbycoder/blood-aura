// Wave 17 — Blood 0.0.26 WASM reliability & soak stress suite.
//
// Exercises ALL TWELVE compiled site/xr/*.wasm bxr.abi v1 worlds through the
// zero-dependency BloodXrWasmSession runner, automatically discovering every
// entry in LIVE_WASM_WORLDS (including aura-earth, aura-synth, aura-studio3d):
//   1. Simultaneous 12-world co-existence, interleaved frames, +0 page growth.
//   2. Chaos input resilience (extreme dt, pointer, mode switches, 6DoF head)
//      with zero WASM traps and zero non-finite transform outputs.
//   3. Three-cycle cold reload / dispose leak & double-dispose idempotency.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  LIVE_WASM_WORLDS,
  BloodXrWasmSession,
} from '../site/js/live-wasm-runner.js';

const ROOT = fileURLToPath(new URL('..', import.meta.url));
const XR_DIR = resolve(ROOT, 'site/xr');
const SUITE_START_MS = performance.now();
const SUITE_START_CPU = process.cpuUsage();

const WORLD_COUNT = 12;
const REQUIRED_LIVE_WORLD_IDS = Object.freeze(['aura-earth', 'aura-synth', 'aura-studio3d']);
const WARMUP_FRAMES = 6;
const INTERLEAVED_FRAMES = 60;
const CHAOS_FRAMES = 60;
const COLD_RELOAD_CYCLES = 3;
const COLD_FRAMES = 20;

// bxr.abi v1 instance record: 12 32-bit words; word 3 is the packed u32 color
// (its float reinterpretation can legitimately be NaN bits), words 0..2 are
// position, 4..7 rotation, 8..10 scale, 11 param.
const INSTANCE_STRIDE_WORDS = 12;
const RAW_TRANSFORM_WORDS = Object.freeze([0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11]);

function worldConfig(world) {
  return { mode: 'ar', blend: 'additive', targetHz: world.targetHz };
}

function loadWorld(world) {
  const bytes = readFileSync(resolve(XR_DIR, `${world.id}.wasm`));
  return BloodXrWasmSession.loadFromBytes(bytes, worldConfig(world));
}

async function bootAllWorlds() {
  const sessions = await Promise.all(
    LIVE_WASM_WORLDS.map(async (world) => ({
      world,
      session: await loadWorld(world),
    })),
  );
  return sessions;
}

function disposeAll(entries) {
  for (const { session } of entries) {
    try {
      if (session && !session.disposed) session.dispose();
    } catch {
      // Best-effort cleanup in finally blocks.
    }
  }
}

// Keep the full instance and raw-memory checks in the timed run, but only
// format diagnostics for malformed values. A scene can emit hundreds per step.
function assertVector(values, size, field, label, index) {
  if (!Array.isArray(values) || values.length !== size) {
    assert.fail(`${label} instance[${index}]: ${field} must be an array of length ${size}`);
  }
  for (let i = 0; i < size; i++) {
    if (!Number.isFinite(values[i])) {
      assert.fail(`${label} instance[${index}]: non-finite ${field}[${i}] (${values[i]})`);
    }
  }
}

function assertFiniteInstance(instance, label, index) {
  assertVector(instance.position, 3, 'position', label, index);
  assertVector(instance.rotation, 4, 'rotation', label, index);
  assertVector(instance.scale, 3, 'scale', label, index);
  if (!Number.isFinite(instance.param)) {
    assert.fail(`${label} instance[${index}]: non-finite param ${instance.param}`);
  }
  const { color, colorBytes } = instance;
  if (color?.length !== 4) assert.fail(`${label} instance[${index}]: invalid color length`);
  if (colorBytes?.length !== 4) assert.fail(`${label} instance[${index}]: invalid colorBytes length`);
  for (let i = 0; i < 4; i++) {
    if (!Number.isFinite(color[i]) || color[i] < 0 || color[i] > 1) {
      assert.fail(`${label} instance[${index}]: invalid color[${i}] (${color[i]})`);
    }
    if (!Number.isInteger(colorBytes[i]) || colorBytes[i] < 0 || colorBytes[i] > 255) {
      assert.fail(`${label} instance[${index}]: invalid colorBytes[${i}] (${colorBytes[i]})`);
    }
  }
}

/**
 * Verifies one stepped bxr.abi frame: counts, draw/material references, finite
 * parsed transforms, and finite raw transform words inside every draw range.
 */
function assertFrameReliability(session, frame, label, { requireRendered = false } = {}) {
  assert.ok(frame && typeof frame === 'object', `${label}: missing frame`);
  assert.equal(frame.isBoot, false, `${label}: stepped frame must not be a boot frame`);
  assert.ok(Number.isInteger(frame.draws) && frame.draws >= 0, `${label}: invalid draws ${frame.draws}`);
  assert.ok(frame.draws <= session.maxDraws, `${label}: draws ${frame.draws} exceed maxDraws ${session.maxDraws}`);
  assert.equal(frame.drawCount, frame.draws, `${label}: drawCount mismatch`);
  assert.equal(frame.drawCalls.length, frame.draws, `${label}: drawCalls length mismatch`);
  assert.ok(Number.isInteger(frame.instanceCount) && frame.instanceCount >= 0, `${label}: invalid instanceCount ${frame.instanceCount}`);
  assert.ok(frame.instanceCount <= session.maxInstances, `${label}: instances ${frame.instanceCount} exceed maxInstances ${session.maxInstances}`);
  assert.equal(frame.instances.length, frame.instanceCount, `${label}: instances length mismatch`);
  assert.ok(frame.reportedInstances >= frame.instanceCount, `${label}: reportedInstances < parsed instances`);
  assert.ok(frame.reportedInstances <= session.maxInstances, `${label}: reportedInstances exceeds maxInstances`);
  assert.ok(Number.isFinite(frame.elapsedUs) && frame.elapsedUs >= 0, `${label}: invalid elapsedUs`);
  assert.ok(Number.isFinite(frame.memoryPages) && frame.memoryPages > 0, `${label}: invalid memoryPages`);

  if (requireRendered) {
    assert.ok(frame.draws > 0, `${label}: expected non-zero draws`);
    assert.ok(frame.instanceCount > 0, `${label}: expected non-zero instances`);
    assert.ok(frame.triangles > 0, `${label}: expected non-zero triangles`);
  }

  for (const draw of frame.drawCalls) {
    assert.ok(Number.isInteger(draw.meshId) && draw.meshId >= 0 && draw.meshId < session.meshCount, `${label}: invalid meshId ${draw.meshId}`);
    assert.ok(Number.isInteger(draw.materialId) && draw.materialId >= 0 && draw.materialId < session.materialCount, `${label}: invalid materialId ${draw.materialId}`);
    assert.ok(Number.isInteger(draw.first) && draw.first >= 0, `${label}: invalid draw first ${draw.first}`);
    assert.ok(Number.isInteger(draw.count) && draw.count >= 0, `${label}: invalid draw count ${draw.count}`);
  }

  for (let i = 0; i < frame.instances.length; i += 1) {
    assertFiniteInstance(frame.instances[i], label, i);
  }

  // Check raw WASM linear-memory transform floats for every drawn instance.
  const rawInst = session.inst;
  for (const draw of frame.drawCalls) {
    const start = Math.min(draw.first, frame.reportedInstances, session.maxInstances);
    const end = Math.min(draw.first + draw.count, frame.reportedInstances, session.maxInstances);
    for (let i = start; i < end; i += 1) {
      const base = i * INSTANCE_STRIDE_WORDS;
      for (const word of RAW_TRANSFORM_WORDS) {
        const value = rawInst[base + word];
        if (!Number.isFinite(value)) {
          assert.fail(`${label}: raw transform word ${word} of instance ${i} is non-finite (${value})`);
        }
      }
    }
  }
}

function snapshotOtherState(session) {
  return {
    disposed: session.disposed,
    h: session.h,
    frameCount: session.frameCount,
    framesStepped: session.framesStepped,
    timeSec: session.timeSec,
    memoryPages: session.memoryPages,
    meshCount: session.meshCount,
    materialCount: session.materialCount,
    lastFrame: session.lastFrame,
  };
}

test('simultaneous 12-world co-existence: parallel boot, 60 interleaved frames, zero interference and +0 page growth', async () => {
  // Every compiled .wasm in site/xr must be one of the twelve catalogued worlds.
  const compiled = readdirSync(XR_DIR)
    .filter((entry) => entry.endsWith('.wasm'))
    .map((entry) => entry.replace(/\.wasm$/, ''))
    .sort();
  assert.equal(LIVE_WASM_WORLDS.length, WORLD_COUNT);
  assert.deepEqual(compiled, LIVE_WASM_WORLDS.map((world) => world.id).sort());
  const liveIds = LIVE_WASM_WORLDS.map((world) => world.id);
  for (const requiredId of REQUIRED_LIVE_WORLD_IDS) {
    assert.ok(liveIds.includes(requiredId), `LIVE_WASM_WORLDS must include ${requiredId}`);
    assert.ok(compiled.includes(requiredId), `site/xr must contain compiled ${requiredId}.wasm`);
  }

  const entries = await bootAllWorlds();
  try {
    assert.equal(entries.length, WORLD_COUNT);

    // All twelve instances must own distinct modules/export objects/linear memories.
    assert.equal(new Set(entries.map(({ session }) => session)).size, WORLD_COUNT);
    assert.equal(new Set(entries.map(({ session }) => session.e)).size, WORLD_COUNT);
    assert.equal(new Set(entries.map(({ session }) => session.e.memory.buffer)).size, WORLD_COUNT);
    assert.equal(new Set(entries.map(({ session }) => session.inst)).size, WORLD_COUNT);
    assert.equal(new Set(entries.map(({ session }) => session.input)).size, WORLD_COUNT);

    for (const { world, session } of entries) {
      assert.equal(session.disposed, false, `${world.id} should be live`);
      assert.equal(session.abiVersion, 1);
      assert.equal(session.version, 1);
      assert.equal(session.config.abiVersion, 1);
      assert.equal(session.targetHz, world.targetHz);
      assert.ok(session.maxInstances > 0 && session.maxDraws > 0);
      assert.ok(session.meshCount > 0 && session.materialCount > 0);

      // Warmup each world independently with gentle in-stage motion.
      for (let f = 0; f < WARMUP_FRAMES; f += 1) {
        const dt = 1 / world.targetHz;
        const frame = session.stepFrame({
          dt,
          timeSec: f * dt,
          pointerX: 0.5 + Math.sin(f * 0.5 + 0.2) * 0.15,
          pointerY: 0.5 + Math.cos(f * 0.4) * 0.15,
          pointerDown: f % 2 === 0,
          mode: 'ar',
          blend: 'additive',
          yaw: Math.sin(f * 0.25) * 0.08,
          pitch: Math.cos(f * 0.2) * 0.04,
          eyeX: 0,
          eyeY: 1.6,
          eyeZ: 0,
        });
        assertFrameReliability(session, frame, `${world.id} warmup ${f}`, { requireRendered: true });
      }
      assert.equal(session.frameCount, WARMUP_FRAMES);
      assert.equal(session.memoryGrowthPages, 0, `${world.id} warmup must not grow memory`);
    }

    const baselines = entries.map(({ world, session }) => {
      const pages = session.memoryPages;
      assert.equal(pages, session.e.memory.buffer.byteLength / 65536, `${world.id} baseline page count`);
      assert.ok(pages > 0);
      return pages;
    });

    let totalMeasuredInstances = 0;

    for (let frameIndex = 0; frameIndex < INTERLEAVED_FRAMES; frameIndex += 1) {
      // Rotate world order each frame so no world always leads the tick.
      for (let offset = 0; offset < WORLD_COUNT; offset += 1) {
        const idx = (frameIndex + offset) % WORLD_COUNT;
        const { world, session } = entries[idx];
        const before = entries.map(({ session: s }) => snapshotOtherState(s));

        const dt = 1 / world.targetHz;
        const pointerX = 0.5 + Math.sin(frameIndex * 0.21 + idx * 0.8) * 0.35;
        const pointerY = 0.5 + Math.cos(frameIndex * 0.17 + idx * 0.6) * 0.35;
        const pinchDown = ((frameIndex + idx) % 6 < 2) || ((frameIndex + idx * 3) % 13 === 5);
        const yaw = Math.sin(frameIndex * 0.11 + idx * 0.4) * 0.35;
        const pitch = Math.sin(frameIndex * 0.07 + idx * 0.3) * 0.12;
        const eyeX = Math.sin(frameIndex * 0.13 + idx) * 0.05;
        const eyeY = 1.6 + Math.sin(frameIndex * 0.17 + idx * 0.6) * 0.02;
        const eyeZ = Math.cos(frameIndex * 0.19 + idx * 0.5) * 0.03;
        const timeSec = (WARMUP_FRAMES + frameIndex) * dt;

        const frame = session.stepFrame({
          dt,
          timeSec,
          pointerX,
          pointerY,
          pointerDown: pinchDown,
          mode: 'ar',
          blend: 'additive',
          yaw,
          pitch,
          eyeX,
          eyeY,
          eyeZ,
        });

        const label = `${world.id} frame ${frameIndex}`;
        assertFrameReliability(session, frame, label, { requireRendered: true });
        totalMeasuredInstances += frame.instanceCount;

        // Memory must remain exactly at the post-warmup baseline.
        assert.equal(frame.memoryPages, baselines[idx], `${label}: memory pages changed`);
        assert.equal(frame.memoryGrowthPages, 0, `${label}: memoryGrowthPages`);
        assert.equal(frame.frameGrowthPages, 0, `${label}: frameGrowthPages`);
        assert.equal(frame.zeroMemoryGrowth, true, `${label}: zeroMemoryGrowth`);
        assert.equal(session.memoryPages, baselines[idx], `${label}: session pages changed`);
        assert.equal(session.e.memory.buffer.byteLength / 65536, baselines[idx], `${label}: linear memory bytes changed`);

        // Active world advanced exactly one frame; every other world is untouched.
        assert.equal(session.frameCount, WARMUP_FRAMES + frameIndex + 1, `${label}: active frameCount`);
        assert.equal(session.lastFrame, frame);
        for (let j = 0; j < WORLD_COUNT; j += 1) {
          if (j === idx) continue;
          const other = entries[j].session;
          const prev = before[j];
          const otherId = entries[j].world.id;
          assert.equal(other.disposed, prev.disposed, `${label}: ${otherId} disposed changed`);
          assert.equal(other.h, prev.h, `${label}: ${otherId} handle changed`);
          assert.equal(other.frameCount, prev.frameCount, `${label}: ${otherId} frameCount interfered`);
          assert.equal(other.framesStepped, prev.framesStepped, `${label}: ${otherId} framesStepped interfered`);
          assert.equal(other.timeSec, prev.timeSec, `${label}: ${otherId} timeSec interfered`);
          assert.equal(other.memoryPages, prev.memoryPages, `${label}: ${otherId} memoryPages interfered`);
          assert.equal(other.meshCount, prev.meshCount, `${label}: ${otherId} meshCount interfered`);
          assert.equal(other.materialCount, prev.materialCount, `${label}: ${otherId} materialCount interfered`);
          assert.equal(other.lastFrame, prev.lastFrame, `${label}: ${otherId} lastFrame interfered`);
        }
      }
    }

    assert.ok(totalMeasuredInstances > 0, 'co-existence run must emit instances');

    for (let i = 0; i < WORLD_COUNT; i += 1) {
      const { world, session } = entries[i];
      assert.equal(session.frameCount, WARMUP_FRAMES + INTERLEAVED_FRAMES, `${world.id} total frames`);
      assert.equal(session.framesStepped, WARMUP_FRAMES + INTERLEAVED_FRAMES, `${world.id} framesStepped`);
      assert.equal(session.memoryPages, baselines[i], `${world.id} final pages`);
      assert.equal(session.memoryGrowthPages, 0, `${world.id} final growth`);
      assert.equal(session.maxMemoryPages, baselines[i], `${world.id} max pages`);
      assert.equal(session.zeroMemoryGrowth, true, `${world.id} zeroMemoryGrowth`);
      const expectedTime = (WARMUP_FRAMES + INTERLEAVED_FRAMES) / world.targetHz;
      assert.ok(
        Math.abs(session.timeSec - expectedTime) < 1e-9,
        `${world.id} timeSec ${session.timeSec} should track its own cadence (${expectedTime})`,
      );
    }
  } finally {
    disposeAll(entries);
  }
});

test('chaos input resilience across all 12 worlds: extreme dt/pointer/mode/head storms trap nothing and keep all emitted transforms finite', async () => {
  assert.equal(LIVE_WASM_WORLDS.length, WORLD_COUNT);
  const entries = await bootAllWorlds();
  try {
    assert.equal(entries.length, WORLD_COUNT);
    const dts = [0, 0.0001, 0.1, 0, 1 / 120, 0.0001, 0.1, 1 / 90];
    const modes = ['ar', 'vr', 'flat', 'ar', 2, 1, 0, 'vr', 'flat', 2];
    const pointerCoords = [-1, 2, -0.5, 1.5, 0, 1, 0.25, -0.999, 2, 0.5, 0.0001, 1.9999];

    const baselines = [];
    for (let idx = 0; idx < entries.length; idx += 1) {
      const { world, session } = entries[idx];
      for (let f = 0; f < 3; f += 1) {
        const frame = session.stepFrame({
          dt: 1 / world.targetHz,
          timeSec: f / world.targetHz,
          pointerX: 0.5,
          pointerY: 0.5,
          pointerDown: false,
          mode: 'ar',
        });
        assertFrameReliability(session, frame, `${world.id} chaos warmup ${f}`, { requireRendered: true });
      }
      baselines.push(session.memoryPages);
    }

    let totalEmittedInstances = 0;
    let totalFramesStepped = 0;

    for (let frameIndex = 0; frameIndex < CHAOS_FRAMES; frameIndex += 1) {
      for (let idx = 0; idx < entries.length; idx += 1) {
        const { world, session } = entries[idx];
        const label = `${world.id} chaos frame ${frameIndex}`;
        const dt = dts[(frameIndex + idx) % dts.length];
        const mode = modes[(frameIndex * 3 + idx) % modes.length];
        const pointerX = pointerCoords[(frameIndex * 5 + idx * 3) % pointerCoords.length];
        const pointerY = pointerCoords[(frameIndex * 7 + idx * 2 + 1) % pointerCoords.length];
        const pinch = frameIndex % 2 === 0 || (frameIndex + idx) % 5 === 0;
        const yaw = [0, Math.PI * 2, -Math.PI * 2, Math.PI / 2, -Math.PI / 2][(frameIndex + idx) % 5];
        const pitch = [0, 1.4, -1.4, 0.7, -0.7, 0.01][(frameIndex + idx * 2) % 6];
        const eyeX = [0, 5, -5, 0.25, -0.25][(frameIndex * 2 + idx) % 5];
        const eyeY = 1.6 + Math.sin(frameIndex * 0.9 + idx) * 3;
        const eyeZ = Math.cos(frameIndex * 0.7 + idx) * 3;
        const timeSec = frameIndex === 0 ? 0 : frameIndex * 0.05;

        let frame;
        try {
          frame = session.stepFrame({
            dt,
            timeSec,
            pointerX,
            pointerY,
            pointerDown: pinch,
            mode,
            blend: ['additive', 'alpha', 'opaque'][(frameIndex + idx) % 3],
            yaw,
            pitch,
            eyeX,
            eyeY,
            eyeZ,
            beat: frameIndex % 3 === 0 ? frameIndex * 0.25 : undefined,
          });
        } catch (error) {
          assert.fail(
            `${label}: WASM trap or runner error (dt=${dt}, mode=${mode}, pointer=${pointerX},${pointerY}): ${error.stack || error.message}`,
          );
        }

        // Chaos may legitimately cull the whole scene (0 draws), so only finite
        // bounds and transform validity are mandatory here.
        assertFrameReliability(session, frame, label, { requireRendered: false });
        assert.ok(frame.draws >= 0 && frame.draws <= session.maxDraws, `${label}: draws bounds`);
        assert.ok(frame.instanceCount >= 0 && frame.instanceCount <= session.maxInstances, `${label}: instance bounds`);
        assert.equal(frame.memoryPages, baselines[idx], `${label}: memory pages changed under chaos`);
        assert.equal(frame.memoryGrowthPages, 0, `${label}: memory growth under chaos`);
        assert.ok(Number.isFinite(session.timeSec), `${label}: session time became non-finite`);
        assert.ok(Number.isFinite(session.meanFrameUs) && session.meanFrameUs >= 0, `${label}: meanFrameUs invalid`);

        totalEmittedInstances += frame.instanceCount;
        totalFramesStepped += 1;
      }
    }

    assert.equal(totalFramesStepped, CHAOS_FRAMES * WORLD_COUNT);
    assert.ok(totalEmittedInstances > 0, 'chaos run should still emit instances on visible frames');

    for (let idx = 0; idx < entries.length; idx += 1) {
      const { world, session } = entries[idx];
      assert.equal(session.disposed, false, `${world.id} should survive chaos`);
      assert.equal(session.frameCount, 3 + CHAOS_FRAMES, `${world.id} chaos frameCount`);
      assert.equal(session.memoryPages, baselines[idx], `${world.id} chaos final pages`);
      assert.equal(session.memoryGrowthPages, 0, `${world.id} chaos final growth`);
      assert.equal(session.zeroMemoryGrowth, true, `${world.id} chaos zeroMemoryGrowth`);
      assert.ok(Number.isFinite(session.meanFrameUs) && Number.isFinite(session.maxFrameUs));
    }
  } finally {
    disposeAll(entries);
  }
});

test('three-cycle cold reload & dispose leak gate across all 12 worlds: repeatable boot, ABI v1, deterministic geometry, idempotent double-dispose', async (t) => {
  assert.equal(LIVE_WASM_WORLDS.length, WORLD_COUNT);
  for (const world of LIVE_WASM_WORLDS) {
    let reference = null;

    for (let cycle = 0; cycle < COLD_RELOAD_CYCLES; cycle += 1) {
      // Fresh cold read from disk every cycle.
      const bytes = readFileSync(resolve(XR_DIR, `${world.id}.wasm`));
      let session = null;
      try {
        session = await BloodXrWasmSession.loadFromBytes(bytes, worldConfig(world));

        // Clean boot + identical bxr.abi v1 contract on every cold reload.
        assert.equal(session.disposed, false, `${world.id} cycle ${cycle}: should boot live`);
        assert.equal(session.abiVersion, 1, `${world.id} cycle ${cycle}: abiVersion`);
        assert.equal(session.version, 1, `${world.id} cycle ${cycle}: version`);
        assert.equal(session.config.abiVersion, 1, `${world.id} cycle ${cycle}: config.abiVersion`);
        assert.equal(session.config.version, 1, `${world.id} cycle ${cycle}: config.version`);
        assert.equal(session.flags.version, 1, `${world.id} cycle ${cycle}: flags.version`);
        assert.equal(session.targetHz, world.targetHz, `${world.id} cycle ${cycle}: targetHz`);
        assert.ok(session.meshCount > 0, `${world.id} cycle ${cycle}: meshCount`);
        assert.ok(session.materialCount > 0, `${world.id} cycle ${cycle}: materialCount`);
        assert.equal(session.meshes.length, session.meshCount, `${world.id} cycle ${cycle}: meshes length`);
        assert.equal(session.materials.length, session.materialCount, `${world.id} cycle ${cycle}: materials length`);
        assert.ok(session.bootFrame && session.bootFrame.draws > 0 && session.bootFrame.instanceCount > 0);

        const identity = {
          meshCount: session.meshCount,
          materialCount: session.materialCount,
          meshVertexCounts: session.meshes.map((mesh) => mesh.vertexCount),
          meshIndexCounts: session.meshes.map((mesh) => mesh.indexCount),
          materialShapes: session.materials.map((material) => [material.shade, material.flags, material.texture]),
          initialPages: session.initialPages,
        };
        if (reference === null) {
          reference = identity;
        } else {
          assert.equal(session.meshCount, reference.meshCount, `${world.id} cycle ${cycle}: deterministic meshCount`);
          assert.equal(session.materialCount, reference.materialCount, `${world.id} cycle ${cycle}: deterministic materialCount`);
          assert.deepEqual(identity.meshVertexCounts, reference.meshVertexCounts, `${world.id} cycle ${cycle}: deterministic mesh vertex counts`);
          assert.deepEqual(identity.meshIndexCounts, reference.meshIndexCounts, `${world.id} cycle ${cycle}: deterministic mesh index counts`);
          assert.deepEqual(identity.materialShapes, reference.materialShapes, `${world.id} cycle ${cycle}: deterministic materials`);
          assert.equal(session.initialPages, reference.initialPages, `${world.id} cycle ${cycle}: deterministic boot pages`);
        }

        const baselinePages = session.memoryPages;
        assert.equal(baselinePages, session.initialPages);

        for (let f = 0; f < COLD_FRAMES; f += 1) {
          const dt = 1 / world.targetHz;
          const frame = session.stepFrame({
            dt,
            timeSec: f * dt,
            pointerX: 0.5 + Math.sin(f * 0.3 + cycle) * 0.25,
            pointerY: 0.5 + Math.cos(f * 0.25 + cycle) * 0.25,
            pointerDown: f % 4 === 0,
            mode: 'ar',
            blend: 'additive',
            yaw: Math.sin(f * 0.15 + cycle) * 0.2,
            pitch: Math.cos(f * 0.12) * 0.06,
            eyeX: Math.sin(f * 0.2) * 0.04,
            eyeY: 1.6 + Math.sin(f * 0.18) * 0.02,
            eyeZ: 0,
          });
          assertFrameReliability(session, frame, `${world.id} cycle ${cycle} frame ${f}`, { requireRendered: true });
          assert.equal(frame.memoryPages, baselinePages, `${world.id} cycle ${cycle} frame ${f}: pages grew`);
          assert.equal(frame.memoryGrowthPages, 0, `${world.id} cycle ${cycle} frame ${f}: memoryGrowthPages`);
        }

        assert.equal(session.frameCount, COLD_FRAMES, `${world.id} cycle ${cycle}: frameCount`);
        assert.equal(session.memoryPages, baselinePages, `${world.id} cycle ${cycle}: session pages`);
        assert.equal(session.memoryGrowthPages, 0, `${world.id} cycle ${cycle}: final growth`);
        assert.equal(session.zeroMemoryGrowth, true, `${world.id} cycle ${cycle}: zeroMemoryGrowth`);
        assert.equal(session.e.memory.buffer.byteLength / 65536, baselinePages, `${world.id} cycle ${cycle}: linear memory bytes`);

        // Clean dispose + safe double-dispose/free idempotency.
        assert.equal(session.dispose(), true, `${world.id} cycle ${cycle}: first dispose returns true`);
        assert.equal(session.disposed, true, `${world.id} cycle ${cycle}: disposed flag`);
        assert.equal(session.h, null, `${world.id} cycle ${cycle}: handle cleared`);
        assert.equal(session.freed, true, `${world.id} cycle ${cycle}: freed flag`);
        assert.equal(session.disposeError, undefined, `${world.id} cycle ${cycle}: dispose should not error`);
        assert.equal(session.dispose(), false, `${world.id} cycle ${cycle}: second dispose is a safe no-op`);
        assert.equal(session.free(), false, `${world.id} cycle ${cycle}: free alias after dispose is a safe no-op`);
        assert.equal(session.disposed, true, `${world.id} cycle ${cycle}: still disposed`);
        assert.equal(session.freed, true, `${world.id} cycle ${cycle}: still freed`);
        assert.throws(
          () => session.stepFrame({ dt: 1 / world.targetHz, timeSec: 1, pointerX: 0.5, pointerY: 0.5, pointerDown: false, mode: 'ar' }),
          /disposed/,
          `${world.id} cycle ${cycle}: stepping disposed session must throw`,
        );
      } finally {
        if (session && !session.disposed) session.dispose();
      }
    }

    assert.ok(reference, `${world.id}: reference boot captured`);
  }

  const elapsedMs = performance.now() - SUITE_START_MS;
  const cpu = process.cpuUsage(SUITE_START_CPU);
  t.diagnostic(`WASM soak used ${elapsedMs.toFixed(1)} ms elapsed and ${((cpu.user + cpu.system) / 1000).toFixed(1)} ms of process CPU time`);
  assert.ok(elapsedMs < 5000, `soak suite should finish in under 5 seconds (took ${elapsedMs.toFixed(1)} ms)`);
});
