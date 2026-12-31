// The 3D worlds inside the Android app: that the checked-in libraries, shaders and pictures belong to the
// sources here, and that the C++ which runs and draws them does what it should.
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, mkdtempSync, readFileSync, readdirSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { ABIS, ROOT, WORLDS, check, libraryName, libraryPath, sourceHash } from '../tools/android-worlds.mjs';
import { BLOOD_VERSION, readBloodVersion, stageBloodWorkspace } from '../tools/blood-workspace.mjs';
import { HEADER, generate } from '../tools/android-shaders.mjs';
import { verifyManifest, verifyNativeLibrary, verifyWeb } from '../tools/verify-release.mjs';
import { PICTURES, buildPreview, pictureName, startPitches } from '../tools/android-world-pictures.mjs';
import { START_PITCH } from '../site/js/world-player.js';

const read = (name) => readFileSync(path.join(ROOT, name), 'utf8');
const ids = WORLDS.map((world) => world.id).sort();
const has = (command) => spawnSync(command, ['--version'], { stdio: 'ignore' }).status === 0;

test('the Android libraries were built from the worlds as they are now', () => {
  assert.deepEqual(check(), []);
});

test('standalone and staged worlds share the compiler and math lock with Android', (t) => {
  const lock = read('package.lock');
  assert.ok(lock.includes(`ref: "refs/tags/v${BLOOD_VERSION}"`));
  for (const { source } of WORLDS) {
    if (source === 'xr-engine') continue;
    assert.equal(readBloodVersion(path.join(ROOT, source)), BLOOD_VERSION, source);
    // Cinema is staged alongside the shared engine, without a separate package.lock.
    if (source !== 'xr-engine/cinema') assert.equal(read(`${source}/package.lock`), lock, source);
  }
  const dir = mkdtempSync(path.join(tmpdir(), 'aura-staged-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  for (const member of ['world', 'xr-engine/cinema']) {
    stageBloodWorkspace(dir, member);
    assert.equal(readBloodVersion(dir), BLOOD_VERSION);
    assert.equal(readFileSync(path.join(dir, 'package.lock'), 'utf8'), lock);
  }
});

test('a compiler or dependency change invalidates the native library fingerprint', (t) => {
  const dir = mkdtempSync(path.join(tmpdir(), 'aura-source-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const world = { source: 'xr-engine' };
  for (const file of ['vendor/blood-xr/engine', 'xr-engine/package.blood', 'workspace.blood', 'package.lock']) {
    cpSync(path.join(ROOT, file), path.join(dir, file), { recursive: true });
  }
  const initial = sourceHash(dir, world);
  for (const file of ['workspace.blood', 'package.lock']) {
    writeFileSync(path.join(dir, file), read(file).replace(BLOOD_VERSION, '0.0.0'));
    assert.notEqual(sourceHash(dir, world), initial, file);
    writeFileSync(path.join(dir, file), read(file));
  }
});

test('each world library matches its processor and supports 16 KB pages', () => {
  for (const abi of Object.keys(ABIS)) {
    for (const id of ids) {
      const bytes = readFileSync(path.join(ROOT, libraryPath(id, abi)));
      verifyNativeLibrary(bytes, `lib/${abi}/${id}.so`);
    }
  }
});

test('release checks reject a single misaligned ELF load segment or incorrect ABI', () => {
  const bytes = readFileSync(path.join(ROOT, libraryPath(ids[0], 'arm64-v8a')));
  assert.throws(() => verifyNativeLibrary(bytes, 'lib/x86_64/test.so'), /Invalid x86_64 ELF/);
  const file = 'lib/arm64-v8a/test.so';
  assert.throws(() => verifyNativeLibrary(bytes.subarray(0, 66), file), /Invalid ELF headers/);
  const size = bytes.readUInt16LE(54);
  const start = Number(bytes.readBigUInt64LE(32));
  const headers = Array.from({ length: bytes.readUInt16LE(56) }, (_, i) => start + i * size);
  const last = headers.filter(offset => bytes.readUInt32LE(offset) === 1).at(-1);
  bytes.writeBigUInt64LE(4096n, last + 48);
  assert.throws(() => verifyNativeLibrary(bytes, file), /16 KB alignment/);
});

test('release checks enforce the APK identity, app drawer privacy and build type', () => {
  const badge = [
    "package: name='com.bloodaura.app' versionCode='3' versionName='1.1.1'",
    "launchable-activity: name='com.bloodaura.app.MainActivity'",
  ].join('\n');
  assert.equal(verifyManifest('release', badge, '1.1.1'), '3');
  assert.equal(verifyManifest('debug', badge + '\napplication-debuggable', '1.1.1'), '3');
  assert.throws(() => verifyManifest('release', badge.replace("versionCode='3'", "versionCode='2'"), '1.1.1'), /version code/);
  assert.throws(() => verifyManifest('release', badge, '1.2.0'), /version code/);
  assert.throws(() => verifyManifest('release', badge + '\nandroid.permission.QUERY_ALL_PACKAGES', '1.1.1'), /visibility/);
  assert.throws(() => verifyManifest('debug', badge, '1.1.1'), /debuggable/);
  assert.throws(() => verifyManifest('release', badge.replace('MainActivity', 'Missing'), '1.1.1'), /launcher/);
});

test('the Android shaders are the engine\'s', () => {
  assert.equal(read(HEADER), generate(), 'Run: node tools/android-shaders.mjs');
});

test('the app lists exactly the worlds that are built, each with a picture', () => {
  const enums = read('android/core-xr/src/main/kotlin/com/bloodaura/core/protocol/AuraEnums.kt');
  const listed = enums.match(/val WORLDS: List<World> = listOf\(([\s\S]*?)\n {4}\)/)[1];
  assert.deepEqual([...listed.matchAll(/World\("([^"]+)"/g)].map((m) => m[1]).sort(), ids);
  assert.deepEqual(Object.keys(startPitches()).sort(), ids);
  assert.deepEqual(START_PITCH, startPitches(), 'the browser and Android should center the same view');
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

test('native world lifetime, streaming revisions and context re-uploads', (t) => {
  const work = mkdtempSync(path.join(tmpdir(), 'aura-module-'));
  t.after(() => rmSync(work, { recursive: true, force: true }));
  const probe = spawnSync('g++', ['-x', 'c++', '-fsyntax-only', '-'], {
    input: '#include <GLES3/gl3.h>\n', encoding: 'utf8',
  });
  if (process.platform !== 'linux' || probe.status !== 0) {
    const reason = 'needs Linux, g++ and GLES headers';
    if (process.env.AURA_REQUIRE_RENDERER === '1') assert.fail(reason);
    return t.skip(reason);
  }
  const cpp = path.join(ROOT, 'android/native-bloodxr/src/main/cpp');
  const program = path.join(work, 'world_module_check');
  const built = spawnSync('g++', ['-std=c++20', '-O1', '-Wall', '-Wextra', '-Werror', '-rdynamic', '-I', cpp,
    path.join(ROOT, 'android/native-bloodxr/src/test/cpp/world_module_check.cpp'),
    path.join(cpp, 'render/world_module.cpp'), '-ldl', '-o', program], { encoding: 'utf8' });
  assert.equal(built.status, 0, built.stderr);
  const ran = spawnSync(program, { encoding: 'utf8' });
  assert.equal(ran.status, 0, ran.stdout + ran.stderr);
});

test('all bundled worlds draw completely and survive graphics suspension with both instance binding paths', (t) => {
  const required = process.env.AURA_REQUIRE_RENDERER === '1';
  const unavailable = (reason) => required ? assert.fail(reason) : t.skip(reason);
  const blood = process.env.BLOOD_BIN || path.join(homedir(), '.blood/bin/blood');
  const pinned = read('workspace.blood').match(/toolchain: "([^"]+)"/)[1];
  const version = spawnSync(blood, ['--version'], { encoding: 'utf8' }).stdout ?? '';
  if (process.platform !== 'linux' || !has('g++') || !version.startsWith(`blood ${pinned} `)) {
    return unavailable(`needs Linux, g++ and Blood ${pinned}`);
  }
  const work = mkdtempSync(path.join(tmpdir(), 'aura-worlds-'));
  t.after(() => rmSync(work, { recursive: true, force: true }));
  // Probe system dependencies separately. A compiler error in the app must fail the test.
  const probe = spawnSync('g++', ['-x', 'c++', '-', '-lEGL', '-lGLESv2', '-o', path.join(work, 'probe')], {
    input: '#include <EGL/egl.h>\n#include <GLES3/gl31.h>\nint main() {}\n', encoding: 'utf8',
  });
  if (probe.status !== 0) return unavailable(`needs the EGL and GLES libraries: ${probe.stderr}`);
  const program = buildPreview(work);
  const made = spawnSync(process.execPath, [path.join(ROOT, 'tools/android-worlds.mjs'), '--desktop', work], { encoding: 'utf8' });
  assert.equal(made.status, 0, made.stderr);
  const pitches = startPitches();
  for (const id of ids) {
    let baseline;
    for (const version of ['3.0', '3.2']) {
      const picture = path.join(work, `${id}-${version}.ppm`);
      const ran = spawnSync(program, [path.join(work, libraryName(id)), picture, '60', '320', '200', String(pitches[id])], {
        encoding: 'utf8', env: { ...process.env, MESA_GLES_VERSION_OVERRIDE: version, AURA_VERIFY_CONTEXT_RESTORE: '1' },
      });
      if (ran.status === 77) return unavailable(`no graphics for GLES ${version}`);
      assert.equal(ran.status, 0, ran.stderr);
      const { draws, skipped, glError, gles, sounds, restored } = JSON.parse(ran.stdout);
      assert.equal(restored, true, `${id} must redraw the same frame in a new GLES ${version} context`);
      if (id === 'aura-beats' || id === 'aura-synth') assert.ok(sounds > 0, `${id} produced no audible events`);
      if (required) assert.equal(gles, version, 'Mesa must exercise both GLES paths');
      assert.ok(draws >= 4, `${id} drew ${draws}`);
      assert.deepEqual({ skipped, glError }, { skipped: 0, glError: 0 }, id);
      const pixels = readFileSync(picture).subarray(-320 * 200 * 3);
      assert.ok(new Set(pixels).size > 40, `${id} is not a flat color`);
      if (baseline) assert.ok(baseline.equals(pixels), `${id} changed between GLES paths`);
      baseline = pixels;
    }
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
