// Verifies Aura Cyber Deck, the Blood XR 120 Hz holographic telemetry workstation: builds the
// standalone Blood 0.0.25 package to wasm, checks the bxr.abi v1 contract, exercises themes,
// live telemetry feeding, bare-hand and pointer slate inspection, AR/VR environments and zero
// wasm memory page growth during warm frames.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-cyberdeck.mjs');
const wasmPath = resolve(root, 'dist/aura-cyberdeck.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-cyberdeck.wasm');

const S = {
  theme: 0, selected: 1, selections: 2, frames: 3, timeMs: 4, targetHz: 5, themeCount: 6,
  slateCount: 7, barCount: 8, version: 9, metricSum: 10, metricAvg: 11, metricPeak: 12,
  focus: 13, swarmNodes: 14, corePhase: 15, metrics: 16, words: 32,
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

function normalize(v) {
  const len = Math.hypot(...v);
  return v.map((x) => x / len);
}

function addScaled(a, b, s) {
  return [a[0] + b[0] * s, a[1] + b[1] * s, a[2] + b[2] * s];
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

/**
 * A bare hand whose thumb and index tips pinch at `pinch` (25 joints, ~9 cm hand, curled middle
 * chain so the tracker reads a clean pinch edge rather than an open palm menu gesture).
 */
function setBarePinchHand(x, hand, pinch, pinched = true) {
  const [px, py, pz] = pinch;
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  x.input[base + abi.HAND_KIND] = abi.HAND_TRACKED_HAND;
  x.input[base + abi.HAND_TRACKED] = abi.TRACKED_GRIP | abi.TRACKED_AIM | abi.TRACKED_JOINTS;
  x.input[base + abi.HAND_TRIGGER] = 0;
  x.input[base + abi.HAND_SQUEEZE] = 0;
  const quat = quatFromTo([0, 0, -1], normalize([0, 0.3, -0.95]));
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
  joints[1] = [...addScaled(wrist, [-0.03, 0.03, -0.01], 1), 0, 0, 0, 1, 0.009];
  joints[2] = [...addScaled(wrist, [-0.05, 0.055, -0.03], 1), 0, 0, 0, 1, 0.009];
  joints[3] = [...addScaled(wrist, [-0.035, 0.075, -0.035], 1), 0, 0, 0, 1, 0.009];
  joints[4] = pinched ? [px - 0.004, py, pz, 0, 0, 0, 1, 0.008] : [px - 0.045, py + 0.04, pz, 0, 0, 0, 1, 0.008];
  const indexBase = addScaled(wrist, [-0.03, 0.028, -0.012], 1);
  const indexTip = pinched ? [px + 0.004, py, pz] : [px + 0.045, py + 0.015, pz];
  for (let j = 5; j <= 9; j++) {
    const f = (j - 5) / 4;
    joints[j] = [...addScaled(indexBase, indexTip.map((v, k) => v - indexBase[k]), f), 0, 0, 0, 1, 0.009];
  }
  const midBase = [px, py - 0.044, pz + 0.032];
  const midPts = [
    midBase,
    addScaled(midBase, [0, 0.005, -0.018], 1),
    addScaled(midBase, [0, 0.010, -0.036], 1),
    addScaled(midBase, [0, 0.030, -0.036], 1),
    addScaled(midBase, [0, 0.030, -0.054], 1),
  ];
  for (let j = 0; j < 5; j++) joints[10 + j] = [...midPts[j], 0, 0, 0, 1, 0.009];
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
  const at = alloc(x, S.words);
  return () => {
    const n = x.e.cyber_state(x.h, at, S.words);
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, S.words));
    return { n, words };
  };
}

function colorBits(x, instIndex) {
  const f = x.inst[instIndex * abi.INSTANCE_STRIDE + abi.INST_COLOR];
  const a = new Float32Array(1);
  a[0] = f;
  return new Uint32Array(a.buffer)[0];
}

/** Instances drawn with one mesh, as position / scale / packed RGB tint. */
function instancesForMesh(x, meshId) {
  const out = [];
  const draws = x.out[abi.OUT_DRAWS];
  for (let d = 0; d < draws; d++) {
    const at = d * abi.DRAW_STRIDE;
    if (x.draws[at + abi.DRAW_MESH] !== meshId) continue;
    const first = x.draws[at + abi.DRAW_FIRST];
    const count = x.draws[at + abi.DRAW_COUNT];
    for (let i = first; i < first + count; i++) {
      const o = i * abi.INSTANCE_STRIDE;
      const bits = colorBits(x, i);
      out.push({
        index: i,
        pos: [x.inst[o], x.inst[o + 1], x.inst[o + 2]],
        scale: [x.inst[o + 8], x.inst[o + 9], x.inst[o + 10]],
        rgb: [bits & 255, (bits >> 8) & 255, (bits >> 16) & 255],
      });
    }
  }
  return out;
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

// Deck layout at head [0, 1.6, 0], yaw 0: side slates and the raised centre slate.
const EYE = [0, 1.6, 0];
const SLATE_L = [-0.7553, 1.84, -1.0581];
const SLATE_C = [0.0, 2.10, -1.42];
const SLATE_R = [0.7553, 1.84, -1.0581];
const REST_L = [-0.34, 1.28, -0.52];
const REST_R = [0.34, 1.28, -0.52];

function stepFrames(x, frames, { mode = abi.MODE_AR, blend = abi.BLEND_ADDITIVE } = {}) {
  for (let frame = 0; frame < frames; frame++) {
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
  }
}

test('build script compiles Aura Cyber Deck to valid wasm and publishes site/xr/aura-cyberdeck.wasm', () => {
  assert.match(buildOutput, /Aura Cyber Deck XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-cyberdeck.wasm');
  assert.ok(existsSync(wasmPath), 'dist/aura-cyberdeck.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-cyberdeck.wasm should exist');
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-cyberdeck.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes);
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free',
    'cyber_state', 'cyber_set_theme', 'cyber_set_metric',
  ]) {
    assert.ok(exports.includes(name), `wasm should export ${name}`);
  }
  const rootWorkspace = readFileSync(resolve(root, 'workspace.blood'), 'utf8');
  assert.ok(!rootWorkspace.includes('cyberdeck'), 'root workspace.blood must stay untouched');
});

test('bxr_boot reports bxr.abi v1, VR+AR+hands wants and 120 Hz target', async () => {
  const { e, h, cfg } = await inspectBoot(wasmBytes);
  assert.ok(typeof h === 'bigint' && h !== 0n, 'bxr_boot should return a handle');
  assert.equal(cfg[abi.CFG_VERSION], abi.VERSION);
  assert.equal(cfg[abi.CFG_VERSION], 1);
  assert.equal(cfg[abi.CFG_WANTS], abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(cfg[abi.CFG_TARGET_HZ], 120);
  assert.ok(cfg[abi.CFG_MAX_INSTANCES] >= 512);
  assert.ok(cfg[abi.CFG_MAX_DRAWS] >= 16);
  assert.ok(cfg[abi.CFG_MAX_EVENTS] >= 32);
  e.bxr_free(h);
});

test('deck draws a spinning topology core, 16 telemetry pillars and 3 curved slates in 120 frames', async () => {
  const x = await Experience.load(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(x.targetHz, 120);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  setBarePinchHand(x, 0, REST_L, false);
  setBarePinchHand(x, 1, REST_R, false);

  let maxInstances = 0;
  let sawCoreMove = false;
  let prevNode = null;
  for (let frame = 0; frame < 120; frame++) {
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    const summary = validateFrame(x, limits);
    maxInstances = Math.max(maxInstances, summary.instances);
    const panels = instancesForMesh(x, 5);
    assert.equal(panels.length, 3, 'three curved slate panels should draw');
    const core = instancesForMesh(x, 0);
    assert.ok(core.length >= 17, `core crystal + 16 orbit nodes should draw, saw ${core.length}`);
    // Orbit nodes visibly orbit around the crystal core.
    if (prevNode) {
      const moved = Math.hypot(
        core[1].pos[0] - prevNode[0], core[1].pos[1] - prevNode[1], core[1].pos[2] - prevNode[2],
      );
      if (moved > 0.001) sawCoreMove = true;
    }
    prevNode = core[1].pos;
    // 16 axes come from the prism mesh: 16 pillars + 16 ticks + 3 accents + 24 glyphs = 59.
    const prisms = instancesForMesh(x, 2);
    assert.ok(prisms.length >= 59, `expected 16 bars + ticks + slate glyphs as prisms, saw ${prisms.length}`);
  }
  assert.ok(maxInstances >= 100, `expected core, rings, pillars, slates and deck dressing; saw ${maxInstances}`);
  assert.ok(sawCoreMove, 'orbit nodes should rotate across frames');

  const st = readState();
  assert.equal(st.n, S.words, 'cyber_state should fill 32 words');
  assert.equal(st.words[S.theme], 0, 'default theme is CRIMSON_OPS');
  assert.equal(st.words[S.selected], 3, 'no slate is selected at boot');
  assert.equal(st.words[S.selections], 0);
  assert.equal(st.words[S.frames], 120);
  assert.equal(st.words[S.timeMs], 999, '120 frames at 1/120 s is 999 ms');
  assert.equal(st.words[S.targetHz], 120);
  assert.equal(st.words[S.themeCount], 3);
  assert.equal(st.words[S.slateCount], 3);
  assert.equal(st.words[S.barCount], 16);
  assert.equal(st.words[S.version], 1);
  const metrics = st.words.slice(S.metrics, S.metrics + 16);
  assert.equal(metrics.length, 16);
  assert.ok(metrics.every((v) => v >= 0 && v <= 100));
  assert.equal(st.words[S.metricSum], metrics.reduce((a, b) => a + b, 0));
  assert.equal(st.words[S.metricAvg], Math.floor(st.words[S.metricSum] / 16));
  assert.equal(st.words[S.metricPeak], Math.max(...metrics));
  assert.equal(st.words[S.selected], 3);
  x.free();
});

test('cyber_set_metric feeds live percentages into pillar heights and cyber_set_theme selects all three palettes', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  setBarePinchHand(x, 0, REST_L, false);
  setBarePinchHand(x, 1, REST_R, false);
  const frame = (f = 0) => {
    x.input[abi.IN_TIME] = f / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    return validateFrame(x, limits);
  };

  // Drive pillar 0 and pillar 15 to opposite extremes, and confirm state and geometry follow.
  frame(0);
  const pillarBars = () => instancesForMesh(x, 2).filter((p) => (
    Math.abs(p.scale[0] - 0.052) < 0.003 && Math.abs(p.scale[2] - 0.032) < 0.003
  ));
  const barBefore = pillarBars();
  assert.equal(barBefore.length, 16, '16 telemetry pillar prisms should draw');
  x.e.cyber_set_metric(x.h, 0, 100);
  x.e.cyber_set_metric(x.h, 15, 0);
  x.e.cyber_set_metric(x.h, 3, 250); // clamps to 100
  x.e.cyber_set_metric(x.h, 99, 77); // out of range is ignored without trapping
  let st = readState();
  assert.equal(st.words[S.metrics], 100);
  assert.equal(st.words[S.metrics + 15], 0);
  assert.equal(st.words[S.metrics + 3], 100);
  assert.equal(st.words[S.metricPeak], 100);
  assert.equal(st.words[S.metricSum], 100 + 52 + 73 + 100 + 58 + 84 + 46 + 69 + 31 + 77 + 60 + 88 + 37 + 66 + 51 + 0);
  for (let f = 1; f <= 90; f++) frame(f);
  const barAfter = pillarBars();
  assert.equal(barAfter.length, 16);
  // Taller bar scales up in Y and rises off its baseline.
  assert.ok(barAfter[0].scale[1] > barBefore[0].scale[1] + 0.08, 'pillar 0 should grow to 100%');
  assert.ok(barAfter[15].scale[1] < barBefore[15].scale[1] - 0.05, 'pillar 15 should shrink to 0%');
  assert.ok(barAfter[0].pos[1] > barBefore[0].pos[1] + 0.04, 'pillar 0 centre should rise');
  assert.ok(barAfter[0].rgb[2] > barBefore[0].rgb[2], 'pillar 0 shifts toward cyan at high load');
  assert.equal(st.words[S.metricSum], 992);

  // Themes: 0 CRIMSON_OPS (red-dominant), 1 PRISM_CYAN (blue-dominant), 2 EMERALD_MATRIX (green-dominant).
  const barStats = () => {
    const bars = instancesForMesh(x, 2).filter((p) => (
      Math.abs(p.scale[0] - 0.052) < 0.003 && Math.abs(p.scale[2] - 0.032) < 0.003
    ));
    const sum = bars.reduce((a, b) => [a[0] + b.rgb[0], a[1] + b.rgb[1], a[2] + b.rgb[2]], [0, 0, 0]);
    return sum;
  };
  const barList = () => instancesForMesh(x, 2).filter((p) => (
    Math.abs(p.scale[0] - 0.052) < 0.003 && Math.abs(p.scale[2] - 0.032) < 0.003
  ));
  x.e.cyber_set_theme(x.h, 0);
  frame(100);
  assert.equal(readState().words[S.theme], 0);
  const crimson = barStats();
  const crimsonBars = barList();
  assert.ok(crimsonBars[0].rgb[0] > crimsonBars[0].rgb[2], 'CRIMSON_OPS starts crimson on the left');
  assert.ok(crimsonBars[15].rgb[2] > crimsonBars[15].rgb[0], 'CRIMSON_OPS sweeps to cyan on the right');

  x.e.cyber_set_theme(x.h, 1);
  frame(101);
  assert.equal(readState().words[S.theme], 1);
  const prism = barStats();
  assert.ok(prism[2] > prism[0], `PRISM_CYAN pillars should lean cyan/violet, got ${prism}`);
  assert.ok(crimson[0] > prism[0] * 1.4, 'CRIMSON_OPS should carry much more red than PRISM_CYAN');

  x.e.cyber_set_theme(x.h, 2);
  frame(102);
  assert.equal(readState().words[S.theme], 2);
  const emerald = barStats();
  assert.ok(emerald[1] > emerald[0], `EMERALD_MATRIX pillars should lean green, got ${emerald}`);
  assert.ok(emerald[1] > crimson[1] * 1.3, 'emerald theme should be much greener than crimson ops');

  x.e.cyber_set_theme(x.h, 9);
  assert.equal(readState().words[S.theme], 2, 'theme index clamps to 2');
  x.free();
});

test('bare-hand pinch selects slates, tilting and glowing them cyan; desktop pointer tap also selects', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  let tick = 0;
  const frame = () => {
    x.input[abi.IN_TIME] = tick / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    tick += 1;
    return validateFrame(x, limits);
  };
  const hold = (left, leftPinch, right, rightPinch, frames) => {
    setBarePinchHand(x, 0, left, leftPinch);
    setBarePinchHand(x, 1, right, rightPinch);
    for (let i = 0; i < frames; i++) frame();
  };

  hold(REST_L, false, REST_R, false, 20);
  const restPanels = instancesForMesh(x, 5);
  const restLeft = restPanels[0];
  assert.equal(restPanels.length, 3);

  // Bare left hand hovers open then pinches the left slate: selection, events, cyan glow and tilt.
  hold(SLATE_L, false, REST_R, false, 4);
  let eventsBefore = 0;
  for (let i = 0; i < 12; i++) {
    setBarePinchHand(x, 0, SLATE_L, true);
    setBarePinchHand(x, 1, REST_R, false);
    x.input[abi.IN_TIME] = tick / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    tick += 1;
    validateFrame(x, limits);
    eventsBefore += x.out[abi.OUT_EVENTS];
  }
  let st = readState();
  assert.equal(st.words[S.selected], 0, 'left bare-hand pinch should select System Health slate');
  assert.equal(st.words[S.selections], 1);
  assert.ok(eventsBefore > 0, 'selecting a slate should emit sound/haptic events');
  hold(SLATE_L, true, REST_R, false, 30);
  st = readState();
  assert.ok(st.words[S.focus] > 850, `selected slate focus should settle high, saw ${st.words[S.focus]}`);
  const focusPanels = instancesForMesh(x, 5);
  const pane = focusPanels[0];
  const distRest = Math.hypot(restLeft.pos[0] - EYE[0], restLeft.pos[1] - EYE[1], restLeft.pos[2] - EYE[2]);
  const distFocus = Math.hypot(pane.pos[0] - EYE[0], pane.pos[1] - EYE[1], pane.pos[2] - EYE[2]);
  assert.ok(distFocus < distRest - 0.06, `selected slate should tilt/pull toward the user (${distRest} -> ${distFocus})`);
  assert.ok(pane.rgb[2] > restLeft.rgb[2], 'selected slate glow should shift toward cyan');
  assert.ok(pane.rgb[1] > restLeft.rgb[1], 'selected slate glow should gain cyan green');
  const bounds = instancesForMesh(x, 4);
  assert.ok(bounds.length >= 1, 'selection reticle should draw');

  // Release, then pinch the right slate with the right bare hand.
  hold(SLATE_L, false, REST_R, false, 6);
  hold(REST_L, false, SLATE_R, false, 4);
  hold(REST_L, false, SLATE_R, true, 14);
  st = readState();
  assert.equal(st.words[S.selected], 2, 'right bare-hand pinch should select Active Swarm Nodes slate');
  assert.equal(st.words[S.selections], 2);

  // Release, then pinch the raised centre slate with the left hand.
  hold(REST_L, false, SLATE_R, false, 6);
  hold(SLATE_C, false, REST_R, false, 4);
  hold(SLATE_C, true, REST_R, false, 14);
  st = readState();
  assert.equal(st.words[S.selected], 1, 'pinch on centre slate selects 120Hz Pipeline');
  assert.equal(st.words[S.selections], 3);
  x.free();

  // Desktop pointer tap in flat mode selects the centre slate through the cursor ray.
  const p = await Experience.load(wasmBytes);
  const pLimits = { maxInstances: p.maxInstances, maxDraws: p.draws.length / abi.DRAW_STRIDE };
  const pRead = makeStateReader(p);
  setupInput(p, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP });
  // Cursor (0, 0.503) aims the 70-degree / 16:10 ray at the raised centre slate.
  p.input[abi.IN_DESKTOP + abi.DESK_X] = 0;
  p.input[abi.IN_DESKTOP + abi.DESK_Y] = 0.503;
  for (let f = 0; f < 5; f++) {
    p.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = 0;
    p.input[abi.IN_TIME] = f / 120;
    p.input[abi.IN_DT] = 1 / 120;
    writeHead(p, EYE, 0);
    p.frame();
    validateFrame(p, pLimits);
  }
  p.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = 1;
  p.input[abi.IN_TIME] = 5 / 120;
  p.input[abi.IN_DT] = 1 / 120;
  writeHead(p, EYE, 0);
  p.frame();
  validateFrame(p, pLimits);
  assert.equal(pRead().words[S.selected], 1, 'desktop pointer tap should select the centre slate');
  assert.equal(pRead().words[S.selections], 1);
  p.free();
});

test('AR keeps pure black passthrough while VR and flat show themed midnight dressing', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  const arFrame = validateFrame(x, limits);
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

  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.frame();
  const vrFrame = validateFrame(x, limits);
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR preview should show a themed sky top');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'VR preview should show a glowing horizon');
  assert.ok(x.env[abi.ENV_SKY_GROUND] > 0, 'VR preview should show a themed ground');
  assert.ok(x.env[abi.ENV_FOG_END] > x.env[abi.ENV_FOG_START], 'VR preview should have depth fog');
  assert.ok(x.env[abi.ENV_LAMP_REACH] > 0);
  const dressing = vrFrame.instances - arFrame.instances;
  assert.ok(dressing >= 8, `VR dressing should add grid, horizon, glows and motes, added ${dressing}`);
  assert.ok(vrFrame.draws > arFrame.draws, 'the midnight grid adds a draw');

  // Each theme retints the VR sky; switching back to AR returns pure black.
  x.e.cyber_set_theme(x.h, 1);
  x.frame();
  const cyanTop = [x.env[abi.ENV_SKY_TOP], x.env[abi.ENV_SKY_TOP + 1], x.env[abi.ENV_SKY_TOP + 2]];
  assert.ok(cyanTop[2] > cyanTop[0], 'PRISM_CYAN sky should be blue-dominant');
  x.e.cyber_set_theme(x.h, 2);
  x.frame();
  const emeraldTop = [x.env[abi.ENV_SKY_TOP], x.env[abi.ENV_SKY_TOP + 1], x.env[abi.ENV_SKY_TOP + 2]];
  assert.ok(emeraldTop[1] > emeraldTop[0], 'EMERALD_MATRIX sky should be green-dominant');
  x.e.cyber_set_theme(x.h, 0);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
  assert.equal(x.env[abi.ENV_SKY_HORIZON], 0);
  assert.equal(x.env[abi.ENV_SKY_GROUND], 0);
  assert.equal(x.env[abi.ENV_SUN_COLOR], 0);
  assert.equal(readState().words[S.theme], 0);
  x.free();
});

test('mesh and material sync hands a renderer valid geometry and additive holographic materials', async () => {
  const x = await Experience.load(wasmBytes);
  setupInput(x, { mode: abi.MODE_VR, blend: abi.BLEND_OPAQUE });
  x.frame();
  const meshCount = x.out[abi.OUT_MESH_COUNT];
  const materialCount = x.out[abi.OUT_MATERIAL_COUNT];
  assert.ok(meshCount >= 7, `expected sphere, halo, prism, ring, torus, slate and grid meshes, got ${meshCount}`);
  assert.ok(materialCount >= 5, `expected crystal, bar, halo, holo and grid materials, got ${materialCount}`);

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
      assert.ok((flags & abi.MATF_ADDITIVE) !== 0, 'holo rings, slates and nodes should be additive');
      assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, 'additive holograms should not write depth');
    }
  }
  assert.ok(shades.has(abi.SHADE_GLOW), 'crystal core and bar pillars use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'rings, slates and nodes use unlit shading');
  assert.ok(shades.has(abi.SHADE_GRID), 'the VR/flat floor uses the grid shader');
  assert.ok(additive >= 4, 'core, bars, halo, holo and grid materials should be additive/blended');
  x.e.blood_free(matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4);
  x.free();
});

test('warm frames across themes, live metrics and inspection do not grow wasm memory', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  setBarePinchHand(x, 0, REST_L, false);
  setBarePinchHand(x, 1, REST_R, false);
  for (let frame = 0; frame < 40; frame++) {
    x.input[abi.IN_TIME] = frame / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    validateFrame(x, limits);
  }
  const bytesBefore = x.e.memory.buffer.byteLength;
  const pagesBefore = bytesBefore / 65536;
  for (let frame = 0; frame < 360; frame++) {
    if (frame % 90 === 0) x.e.cyber_set_theme(x.h, (frame / 90 + 1) % 3);
    x.e.cyber_set_metric(x.h, frame % 16, (frame * 7) % 101);
    x.input[abi.IN_TIME] = (40 + frame) / 120;
    x.input[abi.IN_DT] = 1 / 120;
    writeHead(x, EYE, 0);
    x.frame();
    validateFrame(x, limits);
  }
  const bytesAfter = x.e.memory.buffer.byteLength;
  assert.equal(bytesAfter, bytesBefore, `wasm memory grew during warm frames (${bytesBefore} -> ${bytesAfter})`);
  assert.equal(bytesAfter / 65536, pagesBefore, 'zero wasm page growth expected');
  const st = makeStateReader(x)();
  assert.equal(st.words[S.frames], 400);
  x.free();
});
