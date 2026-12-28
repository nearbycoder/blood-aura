// The 3D worlds inside the Android app: that the checked-in libraries, shaders and pictures belong to the
// sources here, and that the C++ which runs and draws them does what it should.
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, mkdtempSync, readFileSync, readdirSync, renameSync, rmSync, statSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { ABIS, ROOT, WORLDS, check, libraryName, libraryPath } from '../tools/android-worlds.mjs';
import { HEADER, generate } from '../tools/android-shaders.mjs';
import { verifyWeb } from '../tools/verify-release.mjs';
import { PICTURES, buildPreview, pictureName, startPitches } from '../tools/android-world-pictures.mjs';

const read = (name) => readFileSync(path.join(ROOT, name), 'utf8');
const ids = WORLDS.map((world) => world.id).sort();
const has = (command) => spawnSync(command, ['--version'], { stdio: 'ignore' }).status === 0;

test('the Android libraries were built from the worlds as they are now', () => {
  assert.deepEqual(check(), []);
});

test('each library is for the processor its folder says', () => {
  const machines = { 'arm64-v8a': 183, x86_64: 62 };
  for (const abi of Object.keys(ABIS)) {
    for (const id of ids) {
      const head = readFileSync(path.join(ROOT, libraryPath(id, abi))).subarray(0, 20);
      assert.equal(head.toString('latin1', 0, 4), '\x7fELF');
      assert.equal(head.readUInt16LE(18), machines[abi], `${id} for ${abi}`);
    }
  }
});

test('the Android shaders are the engine\'s', () => {
  assert.equal(read(HEADER), generate(), 'Run: node tools/android-shaders.mjs');
});

test('the app lists exactly the worlds that are built, each with a picture', () => {
  const enums = read('android/core-xr/src/main/kotlin/com/bloodaura/core/protocol/AuraEnums.kt');
  const listed = enums.match(/val WORLDS: List<World> = listOf\(([\s\S]*?)\n {4}\)/)[1];
  assert.deepEqual([...listed.matchAll(/World\("([^"]+)"/g)].map((m) => m[1]).sort(), ids);
  assert.deepEqual(Object.keys(startPitches()).sort(), ids);
  assert.deepEqual(readdirSync(PICTURES).filter((name) => name.startsWith('world_')).sort(), ids.map(pictureName).sort());
  for (const id of ids) assert.ok(statSync(path.join(PICTURES, pictureName(id))).size > 1000, id);
});

test('touches become a head and hands', { skip: !has('g++') && 'needs g++' }, () => {
  const work = mkdtempSync(path.join(tmpdir(), 'aura-controls-'));
  try {
    const cpp = path.join(ROOT, 'android/native-bloodxr/src/main/cpp');
    const program = path.join(work, 'controls_check');
    const built = spawnSync('g++', ['-std=c++20', '-O1', '-Wall', '-Wextra', '-Werror', '-I', cpp,
      path.join(ROOT, 'android/native-bloodxr/src/test/cpp/controls_check.cpp'), path.join(cpp, 'render/flat_controls.cpp'), '-o', program], { encoding: 'utf8' });
    assert.equal(built.status, 0, built.stderr);
    const ran = spawnSync(program, { encoding: 'utf8' });
    assert.equal(ran.status, 0, ran.stdout + ran.stderr);
  } finally {
    rmSync(work, { recursive: true, force: true });
  }
});

/** Two worlds that between them use every kind of surface the app draws. */
test('worlds draw completely', async (t) => {
  const blood = process.env.BLOOD_BIN || path.join(homedir(), '.blood/bin/blood');
  // Newer compilers refuse a repository that pins an older one, so only the pinned one will do.
  const pinned = read('workspace.blood').match(/toolchain: "([^"]+)"/)[1];
  const version = spawnSync(blood, ['--version'], { encoding: 'utf8' }).stdout ?? '';
  if (process.platform !== 'linux' || !has('g++') || !version.startsWith(`blood ${pinned} `)) return t.skip(`needs Linux, g++ and Blood ${pinned}`);
  const work = mkdtempSync(path.join(tmpdir(), 'aura-worlds-'));
  try {
    const made = spawnSync(process.execPath, [path.join(ROOT, 'tools/android-worlds.mjs'), '--desktop', work, '--only', 'blood-aura,aura-zen'], { encoding: 'utf8' });
    assert.equal(made.status, 0, made.stderr);
    let program;
    try {
      program = buildPreview(work);
    } catch {
      return t.skip('needs the EGL and GLES libraries');
    }
    for (const id of ['blood-aura', 'aura-zen']) {
      const picture = path.join(work, `${id}.ppm`);
      const ran = spawnSync(program, [path.join(work, libraryName(id)), picture, '60', '320', '200', String(startPitches()[id])], { encoding: 'utf8' });
      if (ran.status === 77) return t.skip('no graphics here');
      assert.equal(ran.status, 0, ran.stderr);
      const { draws, skipped, glError } = JSON.parse(ran.stdout);
      assert.ok(draws > 5, `${id} drew ${draws}`);
      assert.deepEqual({ skipped, glError }, { skipped: 0, glError: 0 }, id);
      const pixels = readFileSync(picture).subarray(-320 * 200 * 3);
      assert.ok(new Set(pixels).size > 40, `${id} is not a flat color`);
    }
  } finally {
    rmSync(work, { recursive: true, force: true });
  }
});

test('the release includes the exact web binary for every Android world', () => {
  verifyWeb();
});

test('a renamed web world cannot pass release verification just by keeping the file count', (t) => {
  const dir = mkdtempSync(path.join(tmpdir(), 'aura-release-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  cpSync(path.join(ROOT, 'site/assets/site-stats.json'), path.join(dir, 'site/assets/site-stats.json'));
  for (const id of ids) cpSync(path.join(ROOT, 'site/xr', id + '.wasm'), path.join(dir, 'site/xr', id + '.wasm'));
  renameSync(path.join(dir, 'site/xr/aura-earth.wasm'), path.join(dir, 'site/xr/other.wasm'));
  assert.throws(() => verifyWeb(dir), /aura-earth\.wasm.*other\.wasm/);
});
