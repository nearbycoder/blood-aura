// Verify the actual APKs and web binaries before packaging. Requires Info-ZIP's unzip.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { effectName } from './android-sounds.mjs';
import { SOUNDS } from '../vendor/blood-xr/host/audio/sounds.js';
import { ABIS, ROOT, WORLDS, check, libraryName, readLock } from './android-worlds.mjs';

function sameFiles(label, actual, expected) {
  const missing = expected.filter(file => !actual.includes(file));
  const extra = actual.filter(file => !expected.includes(file));
  if (missing.length || extra.length || actual.length !== expected.length) {
    throw new Error(`${label} mismatch: missing [${missing}], unexpected [${extra}], expected ${expected.length}, found ${actual.length}`);
  }
}

const digest = bytes => createHash('sha256').update(bytes).digest('hex');

export function verifyWeb(root = ROOT) {
  const dir = join(root, 'site/xr');
  const files = readdirSync(dir).filter(file => file.endsWith('.wasm'));
  const stats = JSON.parse(readFileSync(join(root, 'site/assets/site-stats.json'), 'utf8'));
  sameFiles('Web world files', files, WORLDS.map(({ id }) => id + '.wasm'));
  sameFiles('World manifest', stats.wasmWorlds.map(world => world.file), files);
  for (const { id, file, sha256 } of stats.wasmWorlds) {
    const bytes = readFileSync(join(dir, file));
    if (file !== id + '.wasm' || digest(bytes) !== sha256 || !WebAssembly.validate(bytes)) {
      throw new Error(`Invalid or stale world: ${file}`);
    }
  }
}

export function verifyApk(variant, apk, lock = readLock(), root = ROOT) {
  const entries = execFileSync('unzip', ['-Z1', apk], { encoding: 'utf8' }).trim().split(/\r?\n/);
  // R8 shortens resource paths, so identify the bank by its PCM bytes.
  const effects = new Set(entries.filter(file => file.endsWith('.wav')).map(file =>
    digest(execFileSync('unzip', ['-p', apk, file], { maxBuffer: 16 * 1024 * 1024 }))));
  for (const id of SOUNDS) {
    const path = join(root, 'android/native-bloodxr/src/main/res/raw', effectName(id));
    if (!effects.has(digest(readFileSync(path)))) throw new Error(`${variant} missing or stale effect: ${effectName(id)}`);
  }
  const libs = entries.filter(file => /^lib\/[^/]+\/[^/]+\.so$/.test(file));
  const abis = Object.keys(ABIS).filter(abi => ABIS[abi].sourceSet === 'main' || variant === 'debug');
  sameFiles(`${variant} architectures`, [...new Set(libs.map(file => file.split('/')[1]))], abis);
  for (const abi of abis) {
    const prefix = `lib/${abi}/`;
    const required = ['libbloodxr_host.so', 'libopenxr_loader.so', 'libc++_shared.so'];
    if (abi === 'arm64-v8a') required.push('libbloodaura_neutts.so');
    for (const lib of required) {
      if (!libs.includes(prefix + lib)) throw new Error(`${variant} missing ${prefix + lib}`);
    }
    sameFiles(`${variant} ${abi} worlds`, libs.filter(file => file.startsWith(prefix + 'libworld_')),
      WORLDS.map(({ id }) => prefix + libraryName(id)));
    for (const { id } of WORLDS) {
      const file = prefix + libraryName(id);
      const bytes = execFileSync('unzip', ['-p', apk, file], { maxBuffer: 16 * 1024 * 1024 });
      if (digest(bytes) !== lock.worlds[id].libraries[abi]) throw new Error(`${variant} stale library: ${file}`);
    }
  }
}

export function verifyRelease(root = ROOT) {
  const problems = check(root);
  if (problems.length) throw new Error(problems.join('\n'));
  verifyWeb(root);
  const lock = readLock(root);
  for (const variant of ['debug', 'release']) {
    const dir = join(root, 'android/app/build/outputs/apk', variant);
    const files = readdirSync(dir).filter(file => file.endsWith('.apk'));
    if (files.length !== 1) throw new Error(`Expected one ${variant} APK, found ${files.length}`);
    const apk = join(dir, files[0]);
    verifyApk(variant, apk, lock, root);
    console.log(`${files[0]}: ${statSync(apk).size} bytes, ${WORLDS.length} worlds and ${SOUNDS.length} effects verified`);
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    verifyRelease();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
