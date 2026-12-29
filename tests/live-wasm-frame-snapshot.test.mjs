// Focused behavior tests for BloodXrWasmSession.stepFrame / frame parsing:
// snapshot independence across frames, input record update timing, and frame metadata.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { BloodXrWasmSession } from '../site/js/live-wasm-runner.js';

const ROOT = fileURLToPath(new URL('..', import.meta.url));
const XR_DIR = resolve(ROOT, 'site/xr');

const IN_WORDS = 1024;
const IN_TIME = 0;
const IN_DT = 1;
const IN_VIEW_COUNT = 2;
const IN_MODE = 3;
const IN_DEVICE = 4;
const IN_REFRESH_HZ = 5;
const IN_BLEND = 6;
const IN_BEAT = 7;
const IN_HEAD = 8;
const IN_VIEWS = 16;
const VIEW_STRIDE = 32;
const IN_POINTERS = 544;
const POINTER_STRIDE = 8;
const IN_DESKTOP = 560;
const OUT_WORDS = 32;
const ENV_WORDS = 96;

function close(actual, expected, epsilon = 1e-4, message = '') {
  assert.ok(
    Math.abs(actual - expected) <= epsilon,
    `${message || 'value'} expected ~${expected}, got ${actual}`,
  );
}

async function loadBloodAura() {
  const bytes = readFileSync(resolve(XR_DIR, 'blood-aura.wasm'));
  return BloodXrWasmSession.loadFromBytes(bytes, { mode: 'ar', targetHz: 120 });
}

function snapshotFrame(frame) {
  return {
    frame: frame.frame,
    timeSec: frame.timeSec,
    dt: frame.dt,
    mode: frame.mode,
    pointerX: frame.pointerX,
    pointerY: frame.pointerY,
    pointerDown: frame.pointerDown,
    draws: frame.draws,
    instanceCount: frame.instanceCount,
    output: [...frame.output],
    env: [...frame.env],
    drawCalls: frame.drawCalls.map((draw) => ({ ...draw })),
    instances: frame.instances.map((instance) => ({
      index: instance.index,
      localIndex: instance.localIndex,
      drawIndex: instance.drawIndex,
      meshId: instance.meshId,
      materialId: instance.materialId,
      param: instance.param,
      position: [...instance.position],
      rotation: [...instance.rotation],
      scale: [...instance.scale],
      color: [...instance.color],
      colorBytes: [...instance.colorBytes],
      colorPacked: instance.colorPacked,
      colorHex: instance.colorHex,
    })),
    eventRecords: frame.eventRecords.map((event) => ({
      index: event.index,
      kind: event.kind,
      payload: [...event.payload],
    })),
  };
}

test('stepFrame frames are independent snapshots and later steps do not mutate prior frames', async () => {
  const session = await loadBloodAura();
  try {
    const first = session.stepFrame({
      dt: 1 / 120,
      timeSec: 1 / 120,
      pointerX: 0.2,
      pointerY: 0.8,
      pointerDown: true,
      mode: 'ar',
      yaw: 0.15,
      pitch: -0.1,
    });
    assert.ok(first.instanceCount > 0);
    const firstCopy = snapshotFrame(first);
    const firstInstances = first.instances;
    const firstDraws = first.drawCalls;
    const firstInstance = first.instances[0];
    const firstPosition = firstInstance.position;
    const firstTransform = firstInstance.transform;
    assert.equal(firstPosition, firstInstance.transform.position);
    assert.equal(firstInstance.rotation, firstTransform.rotation);
    assert.equal(firstInstance.scale, firstTransform.scale);

    const second = session.stepFrame({
      dt: 1 / 60,
      timeSec: 2,
      pointerX: 0.75,
      pointerY: 0.25,
      pointerDown: false,
      mode: 'vr',
      yaw: 0.6,
      pitch: 0.25,
    });
    assert.ok(second.instanceCount > 0);

    // The first frame's snapshot is unchanged by the second step.
    assert.deepEqual(snapshotFrame(first), firstCopy);
    assert.notEqual(first, second);
    assert.notEqual(first.instances, second.instances);
    assert.notEqual(first.drawCalls, second.drawCalls);
    assert.notEqual(first.output, second.output);
    assert.notEqual(first.env, second.env);
    assert.notEqual(first.eventRecords, second.eventRecords);
    assert.notEqual(first.instances[0], second.instances[0]);
    assert.notEqual(first.instances[0].position, second.instances[0].position);
    assert.notEqual(first.instances[0].rotation, second.instances[0].rotation);
    assert.notEqual(first.instances[0].scale, second.instances[0].scale);
    assert.notEqual(first.instances[0].color, second.instances[0].color);
    assert.notEqual(first.instances[0].colorBytes, second.instances[0].colorBytes);
    assert.notEqual(first.instances[0].transform, second.instances[0].transform);
    if (first.drawCalls.length && second.drawCalls.length) {
      assert.notEqual(first.drawCalls[0], second.drawCalls[0]);
    }

    // Mutating the latest frame's arrays does not leak into the earlier frame.
    second.instances[0].position[0] = 12345;
    second.instances[0].rotation[3] = -1;
    second.instances[0].color[0] = -99;
    second.instances[0].colorBytes[1] = -99;
    second.output[0] = 9999;
    second.env[0] = 9999;
    if (second.eventRecords.length) second.eventRecords[0].payload[0] = 9999;
    assert.deepEqual(snapshotFrame(first), firstCopy);
    assert.equal(first.instances, firstInstances);
    assert.equal(first.drawCalls, firstDraws);
    assert.equal(first.instances[0], firstInstance);
    assert.equal(first.instances[0].position, firstPosition);
    assert.equal(first.instances[0].transform, firstTransform);
  } finally {
    session.dispose();
  }
});

test('frame snapshots are plain arrays with consistent color bytes, packed colors and metadata', async () => {
  const session = await loadBloodAura();
  try {
    const frame = session.stepFrame({ dt: 1 / 120, timeSec: 0.5, mode: 'ar' });
    assert.ok(Array.isArray(frame.output));
    assert.equal(frame.output.length, OUT_WORDS);
    assert.ok(Array.isArray(frame.env));
    assert.equal(frame.env.length, ENV_WORDS);
    assert.ok(frame.env.every(Number.isFinite));
    assert.equal(frame.output[0], frame.draws);
    assert.equal(frame.output[1], frame.reportedInstances);
    assert.equal(frame.output[4], frame.meshCount);
    assert.equal(frame.output[6], frame.materialCount);
    assert.equal(frame.output[10], frame.triangles);

    for (const instance of frame.instances) {
      const [r, g, b, a] = instance.colorBytes;
      assert.equal(instance.colorPacked, (r | (g << 8) | (b << 16) | (a << 24)) >>> 0);
      assert.equal(instance.color[0], r / 255);
      assert.equal(instance.color[1], g / 255);
      assert.equal(instance.color[2], b / 255);
      assert.equal(instance.color[3], a / 255);
      const expectedHex = `#${[r, g, b].map((v) => v.toString(16).padStart(2, '0')).join('')}`;
      assert.equal(instance.colorHex, expectedHex);
      assert.equal(instance.transform.position, instance.position);
      assert.equal(instance.transform.rotation, instance.rotation);
      assert.equal(instance.transform.scale, instance.scale);
    }
    for (const event of frame.eventRecords) {
      assert.equal(event.payload.length, 7);
      assert.ok(event.payload.every((v) => Number.isInteger(v) && v >= 0 && v <= 0xffffffff));
    }
  } finally {
    session.dispose();
  }
});

test('stepFrame writes the full input record each call without stale fields or unused-word drift', async () => {
  const session = await loadBloodAura();
  try {
    const input = session.input;
    assert.ok(input instanceof Float32Array);
    assert.equal(input.length, IN_WORDS);

    const first = session.stepFrame({
      dt: 1 / 90,
      timeSec: 2.5,
      pointerX: 0.25,
      pointerY: 0.75,
      pointerDown: true,
      mode: 'vr',
      blend: 'alpha',
      device: 'quest',
      viewCount: 2,
      yaw: 0.4,
      pitch: -0.2,
      eyeX: 1.25,
      eyeY: 1.75,
      eyeZ: -0.5,
      beat: 0.75,
    });
    assert.equal(first.frame, 0);
    assert.equal(session.frameCount, 1);
    assert.equal(session.framesStepped, 1);
    close(first.timeSec, 2.5);
    close(first.dt, 1 / 90);
    assert.equal(first.mode, 1);
    assert.equal(first.pointerX, 0.25);
    assert.equal(first.pointerY, 0.75);
    assert.equal(first.pointerDown, true);
    close(session.timeSec, 2.5 + 1 / 90);

    close(input[IN_TIME], 2.5);
    close(input[IN_DT], 1 / 90);
    assert.equal(input[IN_VIEW_COUNT], 2);
    assert.equal(input[IN_MODE], 1);
    assert.equal(input[IN_DEVICE], 2);
    assert.equal(input[IN_REFRESH_HZ], 120);
    assert.equal(input[IN_BLEND], 1);
    close(input[IN_BEAT], 0.75);

    const cy = Math.cos(0.4 / 2);
    const sy = Math.sin(0.4 / 2);
    const cp = Math.cos(-0.2 / 2);
    const sp = Math.sin(-0.2 / 2);
    const expectedQuat = [cy * sp, sy * cp, -sy * sp, cy * cp];
    close(input[IN_HEAD], 1.25);
    close(input[IN_HEAD + 1], 1.75);
    close(input[IN_HEAD + 2], -0.5);
    for (let i = 0; i < 4; i += 1) close(input[IN_HEAD + 3 + i], expectedQuat[i]);

    // Constant 70-degree, 16:10 perspective projection is present in both eye views.
    const f = 1 / Math.tan((70 * Math.PI / 180) / 2);
    const proj = [f / 1.6, 0, 0, 0, 0, f, 0, 0, 0, 0, (120 + 0.05) / (0.05 - 120), -1, 0, 0, (2 * 120 * 0.05) / (0.05 - 120), 0];
    for (const base of [IN_VIEWS + 16, IN_VIEWS + VIEW_STRIDE + 16]) {
      for (let i = 0; i < 16; i += 1) close(input[base + i], proj[i], 1e-4, `projection[${i}]`);
    }
    // Left and right eye translations differ because the right eye is offset along +X.
    assert.notEqual(input[IN_VIEWS + 12], input[IN_VIEWS + VIEW_STRIDE + 12]);

    // Desktop cursor, pointer click and transient second pointer slot.
    close(input[IN_DESKTOP], -0.5);
    close(input[IN_DESKTOP + 1], -0.5);
    assert.equal(input[IN_DESKTOP + 2], 1);
    for (let k = 3; k <= 8; k += 1) assert.equal(input[IN_DESKTOP + k], 0);
    assert.equal(input[IN_POINTERS], 2);
    assert.ok(Number.isFinite(input[IN_POINTERS + 1]));
    assert.ok(Number.isFinite(input[IN_POINTERS + 2]));
    assert.ok(Number.isFinite(input[IN_POINTERS + 3]));
    for (let k = 4; k < POINTER_STRIDE; k += 1) {
      assert.ok(Number.isFinite(input[IN_POINTERS + k]));
    }
    for (let k = 0; k < POINTER_STRIDE; k += 1) {
      assert.equal(input[IN_POINTERS + POINTER_STRIDE + k], 0);
    }
    assert.equal(input[IN_HEAD + 7], 0, 'padding word after head stays zero');
    for (let i = 80; i < IN_POINTERS; i += 1) {
      assert.equal(input[i], 0, `unused input word ${i} should remain zero`);
    }
    for (let i = IN_DESKTOP + 9; i < IN_WORDS; i += 1) {
      assert.equal(input[i], 0, `unused trailing input word ${i} should remain zero`);
    }

    // A host or world may touch reserved words in the shared, writable input
    // view. No old hand or button data should leak into the following frame.
    input[IN_HEAD + 7] = 1;
    input[100] = 1;
    input[IN_POINTERS + POINTER_STRIDE] = 1;
    input[IN_DESKTOP + 12] = 1;
    input[IN_WORDS - 1] = 1;
    const second = session.stepFrame({ dt: 1 / 120, timeSec: 3 });
    assert.equal(second.frame, 1);
    assert.equal(session.frameCount, 2);
    close(second.timeSec, 3);
    close(second.dt, 1 / 120);
    assert.equal(second.mode, 2, 'mode falls back to the booted session mode');
    assert.equal(second.pointerX, 0.5);
    assert.equal(second.pointerY, 0.5);
    assert.equal(second.pointerDown, false);
    close(session.timeSec, 3 + 1 / 120);

    close(input[IN_TIME], 3);
    close(input[IN_DT], 1 / 120);
    assert.equal(input[IN_MODE], 2);
    assert.equal(input[IN_BLEND], session.blend);
    assert.equal(input[IN_DEVICE], session.device);
    assert.equal(input[IN_VIEW_COUNT], 1);
    assert.equal(input[IN_BEAT], -1000);
    for (const i of [IN_HEAD + 7, 100]) assert.equal(input[i], 0);
    close(input[IN_HEAD], 0);
    close(input[IN_HEAD + 1], 1.6);
    close(input[IN_HEAD + 2], 0);
    close(input[IN_HEAD + 3], 0);
    close(input[IN_HEAD + 4], 0);
    close(input[IN_HEAD + 5], 0);
    close(input[IN_HEAD + 6], 1);
    assert.equal(input[IN_DESKTOP], 0);
    assert.equal(input[IN_DESKTOP + 1], 0);
    assert.equal(input[IN_DESKTOP + 2], 0);
    assert.equal(input[IN_POINTERS], 0);
    for (let k = 0; k < POINTER_STRIDE; k += 1) {
      assert.equal(input[IN_POINTERS + POINTER_STRIDE + k], 0);
    }
    for (let i = 80; i < IN_POINTERS; i += 1) {
      assert.equal(input[i], 0, `unused input word ${i} should still be zero`);
    }
  } finally {
    session.dispose();
  }
});

test('stepFrame rejects unbooted and disposed sessions with the existing errors', async () => {
  const unbooted = new BloodXrWasmSession();
  assert.throws(() => unbooted.stepFrame({ dt: 1 / 120 }), /session is not booted/);

  const session = await loadBloodAura();
  session.dispose();
  assert.throws(() => session.stepFrame({ dt: 1 / 120 }), /session has been disposed/);
});
