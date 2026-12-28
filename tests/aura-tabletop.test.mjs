// Verifies Aura Tabletop, the Blood XR 90 Hz spatial Chess & Checkers board: builds the standalone Blood
// 0.0.25 package to wasm, checks the bxr.abi v1 contract, exercises legal moves, captures, checkmate,
// checkers mode, bare-hand pinch-grab magnetic snapping, the floating capture tray, AR/VR environment,
// mesh/material sync and zero WASM memory growth across warm frames.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';

const root = fileURLToPath(new URL('..', import.meta.url));
const buildScript = resolve(root, 'tools/build-tabletop.mjs');
const wasmPath = resolve(root, 'dist/aura-tabletop.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-tabletop.wasm');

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

function headQuat(yaw, pitch = 0) {
  // q = qy(yaw) * qx(pitch)
  const cy = Math.cos(yaw / 2), sy = Math.sin(yaw / 2);
  const cx = Math.cos(pitch / 2), sx = Math.sin(pitch / 2);
  return [cy * sx, sy * cx, -sy * sx, cy * cx];
}

function writeHead(x, pos, yaw = 0, pitch = 0) {
  const quat = headQuat(yaw, pitch);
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
  pitch = 0,
  device = abi.DEVICE_ANDROID_XR,
} = {}) {
  x.input.fill(0);
  x.input[abi.IN_DT] = 1 / 90;
  x.input[abi.IN_TIME] = 0;
  x.input[abi.IN_VIEW_COUNT] = 1;
  x.input[abi.IN_MODE] = mode;
  x.input[abi.IN_DEVICE] = device;
  x.input[abi.IN_REFRESH_HZ] = 90;
  x.input[abi.IN_BLEND] = blend;
  x.input[abi.IN_BEAT] = abi.NO_BEAT;
  writeHead(x, headPos, yaw, pitch);
}

/**
 * Poses a realistic tracked bare hand around `pinch`. Fingers are straight; when `closed`, the thumb
 * and index tips meet (0.4 cm apart) so `bxr.input.Tracker` reports a true index pinch, and when open
 * the tips spread 4 cm apart so the pinch releases cleanly.
 */
function setTrackedHand(x, hand, pinch, closed) {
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
  const J = Array.from({ length: 25 }, () => [pinch[0], pinch[1] - 0.05, pinch[2], 0, 0, 0, 1, 0.009]);
  const put = (j, p) => { J[j] = [pinch[0] + p[0], pinch[1] + p[1], pinch[2] + p[2], 0, 0, 0, 1, 0.009]; };
  put(0, [0, -0.085, 0.015]);       // wrist
  put(11, [0, -0.005, -0.010]);     // middle knuckle, 8.4 cm from the wrist
  const g = closed ? 0.004 : 0.040;
  const tb = [-0.040, -0.004, -0.004], tt = [-g / 2, 0, 0];
  for (let k = 0; k < 4; k++) {
    const t = k / 3;
    put(1 + k, [tb[0] + (tt[0] - tb[0]) * t, tb[1] + (tt[1] - tb[1]) * t, tb[2] + (tt[2] - tb[2]) * t]);
  }
  const ib = [0.045, -0.036, -0.010], it = [g / 2, 0, 0];
  for (let k = 0; k < 5; k++) {
    const t = k / 4;
    put(5 + k, [ib[0] + (it[0] - ib[0]) * t, ib[1] + (it[1] - ib[1]) * t, ib[2] + (it[2] - ib[2]) * t]);
  }
  const bases = [null, null, [0.010, -0.040, 0.0], [0.000, -0.042, 0.002], [-0.012, -0.040, 0.004]];
  for (let f = 2; f <= 4; f++) {
    const b = bases[f];
    // Relaxed fingers: the middle finger bends 90 degrees so this is not an open straight palm.
    const offsets = f === 2
      ? [[0, 0, 0], [0, 0.020, 0], [0, 0.039, 0], [0, 0.039, -0.020], [0, 0.039, -0.040]]
      : [[0, 0, 0], [0, 0.008, 0], [0, 0.016, 0], [0, 0.024, 0], [0, 0.032, 0]];
    for (let k = 0; k < 5; k++) {
      put(f * 5 + k, [b[0] + offsets[k][0], b[1] + offsets[k][1], b[2] + offsets[k][2]]);
    }
  }
  for (let j = 0; j < 25; j++) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    for (let k = 0; k < 8; k++) x.input[at + k] = J[j][k];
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
  const at = alloc(x, 24);
  return () => {
    const n = x.e.tabletop_state(x.h, at, 24);
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, 24));
    return { n, words };
  };
}

const S = {
  mode: 0, turn: 1, lifted: 2, heldFrom: 3, hoverSq: 4, targetSq: 5, selectedSq: 6,
  piecesCyan: 7, piecesCrimson: 8, capturedCyan: 9, capturedCrimson: 10, moves: 11,
  check: 12, checkmate: 13, gameOver: 14, timeMs: 15, targetHz: 16, frames: 17,
  activePieces: 18, trayCount: 19, lastFrom: 20, lastTo: 21, lastCapture: 22, status: 23,
};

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

const SQUARE = 0.08;
const BOARD_Z = -1.1;
const sqPos = (sq) => {
  const file = sq % 8;
  const rank = Math.floor(sq / 8);
  return [(file - 3.5) * SQUARE, BOARD_Z + (3.5 - rank) * SQUARE];
};
const handAt = (sq, height = 1.05) => {
  const [x, z] = sqPos(sq);
  return [x, height, z];
};

test('build script compiles Aura Tabletop to valid wasm and publishes site/xr/aura-tabletop.wasm', () => {
  assert.match(buildOutput, /Aura Tabletop XR wasm/);
  assert.match(buildOutput, /uncompressed:/);
  assert.match(buildOutput, /gzipped:/);
  assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-tabletop.wasm');
  assert.ok(existsSync(wasmPath), 'dist/aura-tabletop.wasm should exist');
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-tabletop.wasm should exist');
  assert.ok(statSync(wasmPath).size > 10_000, 'wasm should not be empty');
  assert.ok(WebAssembly.validate(wasmBytes), 'dist/aura-tabletop.wasm must be valid WebAssembly');
  assert.deepEqual(readFileSync(siteWasmPath), wasmBytes);
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free',
    'tabletop_state', 'tabletop_move', 'tabletop_set_mode', 'tabletop_reset',
  ]) {
    assert.ok(exports.includes(name), `wasm should export ${name}`);
  }
});

test('bxr_boot reports bxr.abi v1, VR+AR+hands wants and 90 Hz target', async () => {
  const { e, h, cfg } = await inspectBoot(wasmBytes);
  assert.ok(typeof h === 'bigint' && h !== 0n, 'bxr_boot should return a handle');
  assert.equal(cfg[abi.CFG_VERSION], abi.VERSION);
  assert.equal(cfg[abi.CFG_VERSION], 1);
  assert.equal(cfg[abi.CFG_WANTS], abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(cfg[abi.CFG_TARGET_HZ], 90);
  assert.ok(cfg[abi.CFG_MAX_INSTANCES] >= 512, 'pool should have room for hundreds of instances');
  assert.ok(cfg[abi.CFG_MAX_DRAWS] >= 16);
  assert.ok(cfg[abi.CFG_MAX_EVENTS] >= 32);
  e.bxr_free(h);
});

test('opening position, legal moves, captures, checkmate, checkers mode and reset', async () => {
  const x = await Experience.load(wasmBytes);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.equal(x.targetHz, 90);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  validateFrame(x, limits);

  let { n, words: st } = readState();
  assert.equal(n, 24, 'tabletop_state should fill 24 words');
  assert.equal(st[S.mode], 0);
  assert.equal(st[S.turn], 0);
  assert.equal(st[S.lifted], 0);
  assert.equal(st[S.piecesCyan], 16);
  assert.equal(st[S.piecesCrimson], 16);
  assert.equal(st[S.activePieces], 32);
  assert.equal(st[S.capturedCyan], 0);
  assert.equal(st[S.capturedCrimson], 0);
  assert.equal(st[S.moves], 0);
  assert.equal(st[S.check], 0);
  assert.equal(st[S.checkmate], 0);
  assert.equal(st[S.gameOver], 0);
  assert.equal(st[S.targetHz], 90);
  assert.equal(st[S.frames], 1);

  // Standard algebraic squares: a1=0 .. h8=63, rank*8+file. e2-e4 then e7-e5.
  assert.equal(x.e.tabletop_move(x.h, 12, 28), 1);
  st = readState().words;
  assert.equal(st[S.turn], 1, 'turn toggles to crimson');
  assert.equal(st[S.moves], 1);
  assert.equal(st[S.lastFrom], 12);
  assert.equal(st[S.lastTo], 28);
  assert.equal(st[S.status], 2);
  assert.equal(x.e.tabletop_move(x.h, 12, 28), 0, 'moving an empty square is rejected');
  assert.equal(x.e.tabletop_move(x.h, 52, 36), 1); // e7-e5
  st = readState().words;
  assert.equal(st[S.turn], 0);

  // e4xd5 capture into the floating tray: Nf3, d7-d5 then exd5.
  assert.equal(x.e.tabletop_move(x.h, 6, 21), 1); // g1-f3
  assert.equal(x.e.tabletop_move(x.h, 51, 35), 1); // d7-d5
  assert.equal(x.e.tabletop_move(x.h, 28, 35), 1); // e4xd5
  st = readState().words;
  assert.equal(st[S.moves], 5);
  assert.equal(st[S.piecesCrimson], 15);
  assert.equal(st[S.capturedCrimson], 1);
  assert.equal(st[S.trayCount], 1);
  assert.equal(st[S.lastCapture], 1, 'captured piece kind is recorded');
  assert.equal(st[S.status], 3);
  assert.equal(st[S.turn], 1);

  // Fool's mate after reset: f3 e5 g4 Qh4#.
  x.e.tabletop_reset(x.h);
  st = readState().words;
  assert.equal(st[S.moves], 0);
  assert.equal(st[S.piecesCyan], 16);
  assert.equal(st[S.piecesCrimson], 16);
  assert.equal(st[S.frames], 1, 'reset keeps the frame counter');
  assert.equal(x.e.tabletop_move(x.h, 13, 21), 1); // f2-f3
  assert.equal(x.e.tabletop_move(x.h, 52, 36), 1); // e7-e5
  assert.equal(x.e.tabletop_move(x.h, 14, 30), 1); // g2-g4
  assert.equal(x.e.tabletop_move(x.h, 59, 31), 1); // d8-h4#
  st = readState().words;
  assert.equal(st[S.check], 1);
  assert.equal(st[S.checkmate], 1);
  assert.equal(st[S.gameOver], 1);
  assert.equal(st[S.status], 6);
  assert.equal(x.e.tabletop_move(x.h, 12, 20), 0, 'no moves after checkmate');

  // Checkers mode lays out 24 discs on dark squares: 12 cyan, 12 crimson.
  x.e.tabletop_set_mode(x.h, 1);
  st = readState().words;
  assert.equal(st[S.mode], 1);
  assert.equal(st[S.piecesCyan], 12);
  assert.equal(st[S.piecesCrimson], 12);
  assert.equal(st[S.activePieces], 24);
  assert.equal(st[S.gameOver], 0);
  assert.equal(st[S.moves], 0);
  // b3-a4, d6-c5, then a4xc5 (jump over c5 into b6? actually b3? sequence: 17->24, 42->33, 24->42).
  assert.equal(x.e.tabletop_move(x.h, 17, 24), 1);
  assert.equal(x.e.tabletop_move(x.h, 42, 33), 1);
  assert.equal(x.e.tabletop_move(x.h, 24, 42), 1);
  st = readState().words;
  assert.equal(st[S.piecesCrimson], 11);
  assert.equal(st[S.capturedCrimson], 1);
  assert.equal(st[S.trayCount], 1);
  assert.equal(st[S.lastCapture], 7, 'checkers disc captured');
  assert.equal(st[S.status], 3);
  assert.equal(st[S.turn], 1);

  // Reset keeps the selected mode; switching back to Chess restores 32 pieces.
  x.e.tabletop_reset(x.h);
  st = readState().words;
  assert.equal(st[S.mode], 1);
  assert.equal(st[S.piecesCyan], 12);
  x.e.tabletop_set_mode(x.h, 0);
  st = readState().words;
  assert.equal(st[S.mode], 0);
  assert.equal(st[S.activePieces], 32);
  x.e.tabletop_set_mode(x.h, 99);
  assert.equal(readState().words[S.mode], 0, 'invalid mode is ignored');
  x.free();
});

test('bare-hand pinch grabs, lifts, highlights targets, snaps into place and captures into the tray', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  const counts = { events: 0, sounds: 0, haptics: 0 };
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });

  let t = 0;
  const step = (hand, sq, closed) => {
    if (hand >= 0) setTrackedHand(x, hand, handAt(sq), closed);
    x.input[abi.IN_TIME] = t;
    x.input[abi.IN_DT] = 1 / 90;
    t += 1 / 90;
    x.frame();
    validateFrame(x, limits);
    readEvents(x, counts);
  };

  // Hover an open hand over e2: hover ring follows without grabbing.
  for (let i = 0; i < 6; i++) step(0, 12, false);
  let st = readState().words;
  assert.equal(st[S.hoverSq], 12, 'open hand hovers e2');
  assert.equal(st[S.lifted], 0);
  assert.equal(st[S.moves], 0);

  // Pinch to grab: the pawn lifts, origin square is selected and valid targets appear.
  for (let i = 0; i < 8; i++) step(0, 12, true);
  st = readState().words;
  assert.equal(st[S.lifted], 1, 'pinch lifts the piece');
  assert.equal(st[S.heldFrom], 12);
  assert.equal(st[S.selectedSq], 12);
  assert.equal(st[S.hoverSq], 12);
  assert.equal(st[S.turn], 0);
  assert.equal(st[S.moves], 0);

  // Drag to e4: the nearest valid target square highlights, magnetic snap awaits release.
  for (let i = 0; i < 12; i++) step(0, 28, true);
  st = readState().words;
  assert.equal(st[S.lifted], 1);
  assert.equal(st[S.targetSq], 28, 'nearest valid target is e4');
  assert.equal(st[S.hoverSq], 28);
  assert.equal(st[S.moves], 0);

  // Open the fingers: snaps into place, toggles turn and records the move.
  for (let i = 0; i < 10; i++) step(0, 28, false);
  st = readState().words;
  assert.equal(st[S.lifted], 0);
  assert.equal(st[S.turn], 1);
  assert.equal(st[S.moves], 1);
  assert.equal(st[S.lastFrom], 12);
  assert.equal(st[S.lastTo], 28);
  assert.equal(st[S.status], 2);

  // Crimson right-hand d7-d5.
  for (let i = 0; i < 8; i++) step(1, 51, true);
  for (let i = 0; i < 10; i++) step(1, 35, true);
  for (let i = 0; i < 10; i++) step(1, 35, false);
  st = readState().words;
  assert.equal(st[S.turn], 0);
  assert.equal(st[S.moves], 2);

  // Cyan left-hand e4xd5: capture snaps into the floating tray.
  for (let i = 0; i < 6; i++) step(0, 28, true);
  for (let i = 0; i < 10; i++) step(0, 35, true);
  st = readState().words;
  assert.equal(st[S.lifted], 1);
  assert.equal(st[S.targetSq], 35, 'capture square highlights as target');
  for (let i = 0; i < 10; i++) step(0, 35, false);
  st = readState().words;
  assert.equal(st[S.lifted], 0);
  assert.equal(st[S.turn], 1);
  assert.equal(st[S.moves], 3);
  assert.equal(st[S.lastFrom], 28);
  assert.equal(st[S.lastTo], 35);
  assert.equal(st[S.lastCapture], 1);
  assert.equal(st[S.piecesCrimson], 15);
  assert.equal(st[S.capturedCrimson], 1);
  assert.equal(st[S.trayCount], 1);
  assert.equal(st[S.status], 3);
  assert.ok(counts.sounds >= 6, 'grabs, snaps and captures emit sounds');
  assert.ok(counts.haptics >= 4, 'hand interactions buzz the active hand');

  // Releasing far from any valid target cancels: the pawn returns to its square.
  for (let i = 0; i < 6; i++) step(1, 52, true); // crimson e7 pawn
  const before = readState().words;
  for (let i = 0; i < 10; i++) step(1, 63, true); // far corner, no legal target
  st = readState().words;
  assert.equal(st[S.lifted], 1);
  assert.equal(st[S.targetSq], 44, 'nearest target is e6 even when the hand is far away');
  for (let i = 0; i < 10; i++) step(1, 63, false);
  st = readState().words;
  assert.equal(st[S.lifted], 0);
  assert.equal(st[S.status], 4);
  assert.equal(st[S.moves], before[S.moves], 'cancelled lift does not count as a move');
  assert.equal(st[S.turn], before[S.turn]);
  x.free();
});

test('desktop pointer drags a piece in flat preview', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  const readState = makeStateReader(x);
  setupInput(x, { mode: abi.MODE_FLAT, blend: abi.BLEND_OPAQUE, device: abi.DEVICE_DESKTOP, pitch: -0.42 });
  x.frame();
  const eye = [0, 1.6, 0];
  const quat = headQuat(0, -0.42);
  const invRotate = (v) => {
    // conjugate quaternion (x,y,z,w) -> (-x,-y,-z,w)
    const [qx, qy, qz, qw] = [-quat[0], -quat[1], -quat[2], quat[3]];
    const vx = v[0], vy = v[1], vz = v[2];
    const ix = qw * vx + qy * vz - qz * vy;
    const iy = qw * vy + qz * vx - qx * vz;
    const iz = qw * vz + qx * vy - qy * vx;
    const iw = -qx * vx - qy * vy - qz * vz;
    return [
      ix * qw + iw * -qx + iy * -qz - iz * -qy,
      iy * qw + iw * -qy + iz * -qx - ix * -qz,
      iz * qw + iw * -qz + ix * -qy - iy * -qx,
    ];
  };
  const half = { wide: 1 / (1 / Math.tan((70 * Math.PI) / 180 / 2) / (16 / 10)), high: 1 / (1 / Math.tan((70 * Math.PI) / 180 / 2)) };
  const cursorFor = (sq) => {
    const [x0, z0] = sqPos(sq);
    const v = invRotate([x0 - eye[0], 0.95 - eye[1], z0 - eye[2]]);
    return [(v[0] / -v[2]) / half.wide, (v[1] / -v[2]) / half.high];
  };
  const drag = (sq, down) => {
    const c = cursorFor(sq);
    x.input[abi.IN_DESKTOP + abi.DESK_X] = c[0];
    x.input[abi.IN_DESKTOP + abi.DESK_Y] = c[1];
    x.input[abi.IN_DESKTOP + abi.DESK_BUTTONS] = down ? 1 : 0;
    x.input[abi.IN_TIME] = 0;
    x.frame();
    validateFrame(x, limits);
  };
  for (let i = 0; i < 6; i++) drag(12, true);
  let st = readState().words;
  assert.equal(st[S.lifted], 1, 'desktop press grabs e2');
  for (let i = 0; i < 10; i++) drag(28, true);
  st = readState().words;
  assert.equal(st[S.targetSq], 28);
  for (let i = 0; i < 6; i++) drag(28, false);
  st = readState().words;
  assert.equal(st[S.lifted], 0);
  assert.equal(st[S.moves], 1);
  assert.equal(st[S.lastFrom], 12);
  assert.equal(st[S.lastTo], 28);
  assert.equal(st[S.turn], 1);
  x.free();
});

test('AR keeps pure black passthrough while VR and flat show the midnight preview', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  const arFrame = validateFrame(x, limits);
  assert.ok(x.out[abi.OUT_ENTITIES] >= 120, 'pools should be pre-allocated as hidden entities');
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
  assert.ok(x.env[abi.ENV_SKY_TOP] > 0, 'VR preview should show a midnight sky top');
  assert.ok(x.env[abi.ENV_SKY_HORIZON] > 0, 'VR preview should show a glowing horizon');
  assert.ok(x.env[abi.ENV_SKY_GROUND] > 0, 'VR preview should show a midnight ground');
  assert.ok(x.env[abi.ENV_FOG_END] > x.env[abi.ENV_FOG_START], 'VR preview should have depth fog');
  assert.ok(x.env[abi.ENV_LAMP_REACH] > 0);
  const dressing = vrFrame.instances - arFrame.instances;
  assert.ok(dressing >= 8, `VR dressing should add grid, glows and motes, added ${dressing}`);
  assert.ok(vrFrame.draws > arFrame.draws, 'the midnight grid adds a draw');

  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  x.frame();
  const arAgain = validateFrame(x, limits);
  assert.equal(x.env[abi.ENV_SKY_TOP], 0);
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
  assert.ok(meshCount >= 10, `expected board, rim, ring, halo and seven piece meshes, got ${meshCount}`);
  assert.ok(materialCount >= 5, `expected tile, line, piece, grid and halo materials, got ${materialCount}`);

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
      assert.ok((flags & abi.MATF_ADDITIVE) !== 0, 'board tiles and rims should be additive');
      assert.ok((flags & abi.MATF_NO_DEPTH_WRITE) !== 0, 'additive rims should not write depth');
    }
  }
  assert.ok(shades.has(abi.SHADE_GLOW), 'pieces and halos use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'board tiles and rims use unlit shading');
  assert.ok(shades.has(abi.SHADE_GRID), 'VR/flat floor uses the grid shader');
  assert.ok(additive >= 3, 'pieces, tiles, rims, rings and halos should be additive');
  x.e.blood_free(matAt, abi.MAX_MATERIALS * abi.MATERIAL_STRIDE * 4);
  x.free();
});

test('warm frames never grow WASM memory', async () => {
  const x = await Experience.load(wasmBytes);
  const limits = { maxInstances: x.maxInstances, maxDraws: x.draws.length / abi.DRAW_STRIDE };
  setupInput(x, { mode: abi.MODE_AR, blend: abi.BLEND_ADDITIVE });
  for (let frame = 0; frame < 90; frame++) {
    x.input[abi.IN_TIME] = frame / 90;
    x.frame();
    validateFrame(x, limits);
  }
  const before = x.e.memory.buffer.byteLength;
  for (let frame = 0; frame < 360; frame++) {
    if (frame === 30) x.e.tabletop_move(x.h, 12, 28);
    if (frame === 60) x.e.tabletop_move(x.h, 51, 35);
    if (frame === 90) x.e.tabletop_move(x.h, 28, 35);
    if (frame === 120) x.e.tabletop_set_mode(x.h, 1);
    if (frame === 150) x.e.tabletop_reset(x.h);
    if (frame === 180) x.e.tabletop_set_mode(x.h, 0);
    x.input[abi.IN_TIME] = (90 + frame) / 90;
    x.frame();
    validateFrame(x, limits);
  }
  assert.equal(x.e.memory.buffer.byteLength, before, 'warm gameplay must not grow WASM memory');
  x.free();
});
