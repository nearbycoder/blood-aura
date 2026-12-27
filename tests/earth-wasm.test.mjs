// Verifies Aura Earth, Blood Aura's 90 Hz additive-optics holographic 3D glob: builds the standalone
// Blood 0.0.22 package to wasm, checks the bxr.abi v1 contract through BloodXrWasmSession, steps 60
// interactive pointer/click frames with finite transforms, checks the pure-black void, meshes,
// materials, city focus exports and exact +0 WASM memory page growth.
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
const buildScript = resolve(root, 'tools/build-earth.mjs');
const wasmPath = resolve(root, 'dist/aura-earth.wasm');
const siteWasmPath = resolve(root, 'site/xr/aura-earth.wasm');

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

const S = {
  selected: 0, spin: 1, zoom: 2, timeMs: 3, frames: 4, targetHz: 5,
  cities: 6, latRings: 7, meridians: 8, auroraRings: 9, satellites: 10,
  flightArcs: 11, continents: 12, entities: 13, pinchHands: 14,
  selectCount: 15, focusFlash: 16, focusLat: 17, focusLon: 18, orbitPhase: 19,
};
const NO_CITY = 0xffffffff;
const CITY = {
  tokyo: { index: 0, lat: 35.6762, lon: 139.6503 },
  london: { index: 2, lat: 51.5074, lon: -0.1278 },
};
const CENTER = [0, 1.45, -1.5];
const EYE = [0, 1.6, 0];
const GLOBE_R = 0.36;
const TILT_Z = -0.409;
const FOV_DEG = 70;
const ASPECT = 16 / 10;
const DEG = Math.PI / 180;

function makeStateReader(x) {
  const at = x.e.blood_alloc(20 * 4, 16) >>> 0;
  assert.ok(at > 0, 'should allocate an earth_state buffer');
  return () => {
    const n = x.e.earth_state(x.h, at, 20) >>> 0;
    const words = Array.from(new Uint32Array(x.e.memory.buffer, at, 20));
    return { n, words };
  };
}

function validateFrame(frame, x) {
  const maxInstances = x.maxInstances;
  const maxDraws = x.maxDraws;
  assert.ok(frame.draws > 0, 'expected non-zero draw commands');
  assert.ok(frame.instanceCount > 0, 'expected non-zero instances');
  assert.ok(frame.draws <= maxDraws, `draws ${frame.draws} exceed ${maxDraws}`);
  assert.ok(frame.instanceCount <= maxInstances, `instances ${frame.instanceCount} exceed ${maxInstances}`);
  assert.ok(frame.triangles > 0, 'expected non-zero triangles');
  assert.ok(frame.meshCount > 0 && frame.meshCount <= 64, `expected a small mesh pool, got ${frame.meshCount}`);
  assert.ok(frame.materialCount > 0 && frame.materialCount <= abi.MAX_MATERIALS);

  assert.equal(frame.drawCalls.length, frame.draws);
  assert.equal(frame.instances.length, frame.reportedInstances);
  let covered = 0;
  for (const draw of frame.drawCalls) {
    assert.ok(draw.meshId < frame.meshCount, `draw mesh ${draw.meshId} >= mesh count ${frame.meshCount}`);
    assert.ok(draw.materialId < frame.materialCount, `draw material ${draw.materialId} >= material count ${frame.materialCount}`);
    assert.ok(draw.count > 0, 'draw should carry instances');
    assert.ok(draw.first + draw.count <= frame.reportedInstances, `draw range ${draw.first}+${draw.count} exceeds instances`);
    covered += draw.count;
  }
  assert.equal(covered, frame.reportedInstances, 'draw ranges should cover every instance exactly once');

  for (const inst of frame.instances) {
    for (const v of inst.position) assert.ok(Number.isFinite(v), 'instance position must be finite');
    for (const v of inst.rotation) assert.ok(Number.isFinite(v), 'instance rotation must be finite');
    for (const v of inst.scale) assert.ok(Number.isFinite(v), 'instance scale must be finite');
    assert.ok(Number.isFinite(inst.param), 'instance param must be finite');
    const qLen = Math.hypot(...inst.rotation);
    assert.ok(qLen > 1e-6, 'instance rotation should be a non-zero quaternion');
  }
}

function validatePureBlack(x) {
  const env = x.env;
  for (const key of [
    abi.ENV_SUN_COLOR, abi.ENV_SUN_COLOR + 1, abi.ENV_SUN_COLOR + 2,
    abi.ENV_SKY_TOP, abi.ENV_SKY_TOP + 1, abi.ENV_SKY_TOP + 2,
    abi.ENV_SKY_HORIZON, abi.ENV_SKY_HORIZON + 1, abi.ENV_SKY_HORIZON + 2,
    abi.ENV_SKY_GROUND, abi.ENV_SKY_GROUND + 1, abi.ENV_SKY_GROUND + 2,
  ]) {
    assert.equal(env[key], 0, `environment word ${key} should be pure black`);
  }
  assert.equal(env[abi.ENV_FOG_START], 0);
  assert.equal(env[abi.ENV_FOG_END], 0);
  assert.equal(env[abi.ENV_LAMP_REACH], 0);
  assert.equal(env[abi.ENV_EXPOSURE], 1);
  assert.deepEqual(x.clearColor, [0, 0, 0, 1]);
  assert.equal(x.clearColorHex, '#000000');
}

function quatMul(a, b) {
  const [ax, ay, az, aw] = a;
  const [bx, by, bz, bw] = b;
  return [
    aw * bx + ax * bw + ay * bz - az * by,
    aw * by - ax * bz + ay * bw + az * bx,
    aw * bz + ax * by - ay * bx + az * bw,
    aw * bw - ax * bx - ay * by - az * bz,
  ];
}

function quatApply(q, v) {
  const [qx, qy, qz, qw] = q;
  const [vx, vy, vz] = v;
  const tx = 2 * (qy * vz - qz * vy);
  const ty = 2 * (qz * vx - qx * vz);
  const tz = 2 * (qx * vy - qy * vx);
  return [
    vx + qw * tx + (qy * tz - qz * ty),
    vy + qw * ty + (qz * tx - qx * tz),
    vz + qw * tz + (qx * ty - qy * tx),
  ];
}

function projectCity(spinMilli, zoomMilli, cityLat, cityLon) {
  const spinRad = ((spinMilli % 360000) / 1000) * DEG;
  const lat = cityLat * DEG;
  const lon = cityLon * DEG;
  const local = [
    Math.cos(lat) * Math.sin(lon),
    Math.sin(lat),
    Math.cos(lat) * Math.cos(lon),
  ];
  const spin = [0, Math.sin(spinRad / 2), 0, Math.cos(spinRad / 2)];
  const tilt = [0, 0, Math.sin(TILT_Z / 2), Math.cos(TILT_Z / 2)];
  const rot = quatMul(tilt, spin);
  const r = GLOBE_R * (zoomMilli / 1000);
  const world = quatApply(rot, local).map((v, k) => CENTER[k] + v * r);
  const dx = world[0] - EYE[0];
  const dy = world[1] - EYE[1];
  const depth = -(world[2] - EYE[2]);
  assert.ok(depth > 0.1, `city should be in front of the camera, depth=${depth}`);
  const f = 1 / Math.tan((FOV_DEG * DEG) / 2);
  const ndcX = (dx / depth) * f / ASPECT;
  const ndcY = (dy / depth) * f;
  return {
    pointerX: (ndcX + 1) / 2,
    pointerY: (1 - ndcY) / 2,
    world,
  };
}

test('build script compiles Aura Earth to valid wasm and publishes site/xr/aura-earth.wasm', () => {
  if (hasBloodCompiler) {
    assert.match(buildOutput, /Aura Earth XR wasm/);
    assert.match(buildOutput, /uncompressed:/);
    assert.match(buildOutput, /gzipped:/);
    assert.ok(buildOutput.includes(wasmPath), 'build log should name dist/aura-earth.wasm');
    assert.ok(existsSync(wasmPath), 'dist/aura-earth.wasm should exist');
    assert.deepEqual(readFileSync(wasmPath), wasmBytes);
  }
  assert.ok(existsSync(siteWasmPath), 'site/xr/aura-earth.wasm should exist');
  assert.ok(statSync(siteWasmPath).size > 10_000, 'wasm should not be empty');
  assert.equal(wasmBytes[0], 0x00);
  assert.equal(wasmBytes[1], 0x61);
  assert.equal(wasmBytes[2], 0x73);
  assert.equal(wasmBytes[3], 0x6d);
  assert.equal(wasmBytes.readUInt32LE(4), 1);
  assert.ok(WebAssembly.validate(wasmBytes), 'site/xr/aura-earth.wasm must be valid WebAssembly');
  const exports = WebAssembly.Module.exports(new WebAssembly.Module(wasmBytes)).map((e) => e.name);
  for (const name of [
    'bxr_boot', 'bxr_frame', 'bxr_step', 'bxr_mesh_info', 'bxr_copy_mesh',
    'bxr_copy_materials', 'bxr_free', 'earth_state', 'earth_select',
    'earth_cycle_city', 'earth_set_zoom', 'earth_set_spin',
  ]) {
    assert.ok(exports.includes(name), `wasm should export ${name}`);
  }
});

test('bxr_boot through BloodXrWasmSession reports bxr.abi v1, VR+AR+hands wants and 90 Hz target', async () => {
  const x = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar',
    blend: 'additive',
    device: 'desktop',
  });
  assert.equal(x.abiVersion, 1);
  assert.equal(x.config.abiVersion, 1);
  assert.equal(x.config.abiTargetHz, 90);
  assert.equal(x.targetHz, 90);
  assert.equal(x.wants, abi.WANT_VR | abi.WANT_AR | abi.WANT_HANDS);
  assert.ok(x.maxInstances >= 512, 'pool should have room for hundreds of instances');
  assert.ok(x.maxDraws >= 16);
  assert.ok(x.maxEvents >= 32);
  assert.equal(x.meshCount, 7, 'expected globe, land, halo, ring, arc, reticle and beacon meshes');
  assert.equal(x.materialCount, 5, 'expected core, land, halo, line and aurora materials');

  // Every mesh carries real finite geometry.
  for (let id = 0; id < x.meshes.length; id++) {
    const mesh = x.meshes[id];
    assert.ok(mesh.vertexCount > 0 && mesh.indexCount > 0, `mesh ${id} should have geometry`);
    assert.equal(mesh.indexCount % 3, 0, `mesh ${id} index count should be a triangle list`);
    assert.ok(mesh.triangles > 0, `mesh ${id} should have triangles`);
    assert.ok(mesh.vertices.every((v) => Number.isFinite(v)), `mesh ${id} vertices should be finite`);
    let maxIndex = 0;
    for (const index of mesh.indices) {
      assert.ok(index < mesh.vertexCount, `mesh ${id} index ${index} out of range`);
      if (index > maxIndex) maxIndex = index;
    }
    assert.ok(maxIndex > 0, `mesh ${id} should use more than one vertex`);
  }

  // Every material is finite, additive and depth-write-free; glow and unlit shades are both present.
  const shades = new Set();
  for (const material of x.materials) {
    for (const v of [...material.color, ...material.emissive, ...material.params]) {
      assert.ok(Number.isFinite(v), `material ${material.index} should be finite`);
    }
    assert.ok(Number.isFinite(material.roughness) && Number.isFinite(material.metallic));
    assert.ok((material.flags & abi.MATF_ADDITIVE) !== 0, `material ${material.index} should be additive`);
    assert.ok((material.flags & abi.MATF_NO_DEPTH_WRITE) !== 0, `material ${material.index} should not write depth`);
    assert.ok(material.additive);
    shades.add(material.shade);
  }
  assert.ok(shades.has(abi.SHADE_GLOW), 'globe core, continents, beacons, aurora and halos use glow shading');
  assert.ok(shades.has(abi.SHADE_UNLIT), 'wireframe rings, arcs, rings and reticle use unlit shading');

  const readState = makeStateReader(x);
  let st = readState();
  assert.equal(st.n, 20, 'earth_state should fill 20 words');
  let w = st.words;
  assert.equal(w[S.selected], NO_CITY);
  assert.equal(w[S.zoom], 1000);
  assert.equal(w[S.targetHz], 90);
  assert.equal(w[S.cities], 6);
  assert.equal(w[S.latRings], 9);
  assert.equal(w[S.meridians], 12);
  assert.equal(w[S.auroraRings], 4);
  assert.equal(w[S.satellites], 4);
  assert.equal(w[S.flightArcs], 4);
  assert.equal(w[S.continents], 12);
  assert.equal(w[S.entities], 75);
  assert.equal(w[S.pinchHands], 0);
  assert.equal(w[S.selectCount], 0);
  assert.ok(w[S.frames] >= 1, 'boot frame should have stepped once');

  validateFrame(x.bootFrame, x);
  assert.equal(x.bootFrame.output[abi.OUT_ENTITIES], 75, 'all pool entities should be pre-allocated as hidden entities');
  validatePureBlack(x);

  // Exports drive focus, cycle, zoom and spin directly.
  x.e.earth_select(x.h, CITY.tokyo.index);
  w = readState().words;
  assert.equal(w[S.selected], CITY.tokyo.index);
  assert.equal(w[S.selectCount], 1);
  assert.equal(w[S.focusLat], Math.round((CITY.tokyo.lat + 90) * 1000));
  assert.equal(w[S.focusLon], Math.round((CITY.tokyo.lon + 180) * 1000));
  x.e.earth_cycle_city(x.h);
  assert.equal(readState().words[S.selected], 1);
  x.e.earth_select(x.h, 99);
  assert.equal(readState().words[S.selected], NO_CITY);
  x.e.earth_set_zoom(x.h, 1);
  assert.equal(readState().words[S.zoom], 650);
  x.e.earth_set_zoom(x.h, 99_999);
  assert.equal(readState().words[S.zoom], 1650);
  x.e.earth_set_zoom(x.h, 1000);
  x.e.earth_set_spin(x.h, 90_000);
  assert.equal(readState().words[S.spin], 90_000);
  x.free();
});

test('60 interactive pointer/click frames keep finite transforms and exact +0 memory page growth', async () => {
  const x = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar',
    blend: 'additive',
    device: 'desktop',
  });
  const readState = makeStateReader(x);

  // Warm up the allocator and state buffer before measuring steady state.
  for (let i = 0; i < 24; i++) {
    const frame = x.stepFrame({
      dt: 1 / 90,
      timeSec: i / 90,
      pointerX: 0.2 + 0.4 * (i / 24),
      pointerY: 0.25 + 0.08 * Math.sin(i * 0.4),
      pointerDown: i < 12,
    });
    validateFrame(frame, x);
    validatePureBlack(x);
  }
  const warmBytes = x.e.memory.buffer.byteLength;
  const warmPages = warmBytes / 65536;
  assert.equal(x.frameGrowthPages, 0, 'warm-up should leave the page count steady');

  let maxInstances = 0;
  let sawSelected = false;
  let sawSpinChange = false;
  let selectedAtClick = NO_CITY;
  let selectCountAfterClick = 0;
  let cyclicCity = NO_CITY;
  let cycles = 0;
  const spinAtWarm = readState().words[S.spin];

  for (let frameIndex = 0; frameIndex < 60; frameIndex++) {
    const timeSec = (24 + frameIndex) / 90;
    let pointerX = 0.5;
    let pointerY = 0.5;
    let pointerDown = false;

    if (frameIndex < 20) {
      // Drag across the page to spin the globe.
      pointerX = 0.18 + 0.50 * (frameIndex / 19);
      pointerY = 0.22 + 0.08 * Math.sin(frameIndex * 0.35);
      pointerDown = true;
    } else if (frameIndex === 20) {
      // Release after the drag.
      pointerX = 0.68;
      pointerY = 0.22;
      pointerDown = false;
    } else if (frameIndex === 30) {
      // Click the projected London beacon with the current globe spin.
      const st = readState().words;
      const target = projectCity(st[S.spin], st[S.zoom], CITY.london.lat, CITY.london.lon);
      assert.ok(target.pointerX > 0 && target.pointerX < 1, 'London x should project inside the page');
      assert.ok(target.pointerY > 0 && target.pointerY < 1, 'London y should project inside the page');
      pointerX = target.pointerX;
      pointerY = target.pointerY;
      pointerDown = true;
    } else if (frameIndex === 31) {
      // Release the click over London.
      const st = readState().words;
      const target = projectCity(st[S.spin], st[S.zoom], CITY.london.lat, CITY.london.lon);
      pointerX = target.pointerX;
      pointerY = target.pointerY;
      pointerDown = false;
    } else if (frameIndex === 45) {
      // Press empty space at a corner.
      pointerX = 0.08;
      pointerY = 0.08;
      pointerDown = true;
    } else if (frameIndex === 46) {
      // Release without dragging: cycles the focused city beacon.
      pointerX = 0.08;
      pointerY = 0.08;
      pointerDown = false;
    } else if (frameIndex >= 50) {
      // Another small drag to keep interacting while the loop closes.
      pointerX = 0.30 + 0.25 * ((frameIndex - 50) / 9);
      pointerY = 0.70;
      pointerDown = true;
    } else {
      pointerX = 0.5 + 0.15 * Math.sin(frameIndex * 0.3);
      pointerY = 0.5 + 0.10 * Math.cos(frameIndex * 0.25);
      pointerDown = false;
    }

    const frame = x.stepFrame({
      dt: 1 / 90,
      timeSec,
      pointerX,
      pointerY,
      pointerDown,
    });
    validateFrame(frame, x);
    validatePureBlack(x);
    if (frame.instanceCount > maxInstances) maxInstances = frame.instanceCount;

    const bytesNow = x.e.memory.buffer.byteLength;
    assert.equal(bytesNow, warmBytes, `wasm memory grew from ${warmBytes} to ${bytesNow} bytes on interactive frame ${frameIndex}`);
    assert.equal(bytesNow / 65536, warmPages, `page count changed on interactive frame ${frameIndex}`);
    assert.equal(frame.frameGrowthPages, 0, `frame ${frameIndex} should report +0 page growth`);
    assert.equal(frame.pageGrowthPages, 0, `frame ${frameIndex} should report +0 page growth`);
    assert.equal(frame.zeroGrowth, true, `frame ${frameIndex} should be zero-growth`);
    assert.equal(x.memoryGrowthPages, 0, `session memory growth should remain 0 on frame ${frameIndex}`);
    assert.equal(x.zeroMemoryGrowth, true);

    const st = readState().words;
    if (st[S.selected] < 6) sawSelected = true;
    if (st[S.spin] !== spinAtWarm) sawSpinChange = true;
    if (frameIndex === 30) {
      selectedAtClick = st[S.selected];
      selectCountAfterClick = st[S.selectCount];
    }
    if (frameIndex === 46) {
      cyclicCity = st[S.selected];
      cycles = st[S.selectCount];
    }
  }

  assert.ok(sawSpinChange, 'pointer drag should change the globe spin');
  assert.equal(selectedAtClick, CITY.london.index, 'clicking the projected London beacon should focus London');
  assert.ok(selectCountAfterClick >= 1, 'clicking a city beacon should increment select_count');
  assert.equal(cyclicCity, CITY.london.index + 1, 'clicking and releasing empty space should cycle the focused city');
  assert.ok(cycles > selectCountAfterClick, 'cycling should increment select_count');
  assert.ok(sawSelected, 'interactive loop should observe focused city beacons');
  assert.ok(maxInstances >= 60, `warm frames should draw the whole globe, saw ${maxInstances}`);
  assert.equal(x.e.memory.buffer.byteLength, warmBytes, 'exact +0 WASM memory growth across 60 interactive frames');
  assert.equal(x.frameCount, 84, 'boot + 24 warm + 60 interactive frames');
  x.free();
});

test('AR pure-black void survives pointer interaction with a live globe clock', async () => {
  const x = await BloodXrWasmSession.loadFromBytes(wasmBytes, {
    mode: 'ar',
    blend: 'additive',
    device: 'desktop',
  });
  const readState = makeStateReader(x);
  for (let i = 0; i < 20; i++) {
    const frame = x.stepFrame({
      dt: 1 / 90,
      timeSec: i / 90,
      pointerX: 0.25 + 0.5 * (i / 20),
      pointerY: 0.4,
      pointerDown: i < 10,
    });
    validateFrame(frame, x);
    validatePureBlack(x);
  }
  const before = readState().words;
  for (let i = 0; i < 15; i++) {
    const frame = x.stepFrame({
      dt: 1 / 90,
      timeSec: (20 + i) / 90,
      pointerX: 0.5 + 0.1 * Math.sin(i * 0.4),
      pointerY: 0.5,
      pointerDown: false,
    });
    validateFrame(frame, x);
    validatePureBlack(x);
  }
  const during = readState().words;
  assert.ok(during[S.timeMs] > before[S.timeMs], 'globe clock should advance across live frames');
  assert.ok(during[S.spin] !== before[S.spin], 'automatic spin should advance across live frames');
  assert.equal(during[S.frames], before[S.frames] + 15, 'frames should tick on every stepped frame');
  assert.equal(during[S.targetHz], 90);
  x.free();
});
