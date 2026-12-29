// Verify the actual APKs and web binaries before packaging. Requires unzip and Android Build Tools.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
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

function buildTool(name) {
  const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
  if (!sdk) return name;
  const tools = join(sdk, 'build-tools');
  const candidates = readdirSync(tools).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }));
  for (const dir of candidates) {
    const file = join(tools, dir, process.platform === 'win32' ? name + '.exe' : name);
    if (existsSync(file)) return file;
  }
  return name;
}

// Verify the loader's PT_LOAD mappings, which are independent of the APK's ZIP alignment.
export function verifyNativeLibrary(bytes, file) {
  const [, abi] = file.split('/');
  const machine = { 'arm64-v8a': 183, x86_64: 62 }[abi];
  if (bytes.length < 64 || bytes.toString('latin1', 0, 6) !== '\x7fELF\x02\x01' ||
      bytes.readUInt16LE(18) !== machine) throw new Error(`Invalid ${abi} ELF library: ${file}`);
  const start = Number(bytes.readBigUInt64LE(32));
  const size = bytes.readUInt16LE(54);
  const count = bytes.readUInt16LE(56);
  if (size < 56 || start + size * count > bytes.length) throw new Error(`Invalid ELF headers: ${file}`);
  let loads = 0;
  let fileBacked = false;
  const length = BigInt(bytes.length);
  for (let i = 0; i < count; i++) {
    const header = start + i * size;
    if (bytes.readUInt32LE(header) !== 1) continue;
    loads++;
    const offset = bytes.readBigUInt64LE(header + 8);
    const address = bytes.readBigUInt64LE(header + 16);
    const fileSize = bytes.readBigUInt64LE(header + 32);
    const memorySize = bytes.readBigUInt64LE(header + 40);
    const alignment = bytes.readBigUInt64LE(header + 48);
    if (fileSize > memorySize || offset + fileSize > length) {
      throw new Error(`ELF segment ${i} exceeds file bounds: ${file}`);
    }
    if (fileSize > 0n) fileBacked = true;
    if (alignment < 16384n || alignment % 16384n || (address - offset) % 16384n) {
      throw new Error(`ELF segment ${i} requires 16 KB alignment: ${file}`);
    }
  }
  if (!loads) throw new Error(`No loadable ELF segments: ${file}`);
  if (!fileBacked) throw new Error(`No file-backed ELF segments: ${file}`);
}

export function verifyManifest(variant, badging, version) {
  const pkg = badging.match(/^package: name='com\.bloodaura\.app' versionCode='(\d+)' versionName='([^']+)'/m);
  if (!pkg || pkg[2] !== version || Number(pkg[1]) < 2) {
    throw new Error(`${variant} APK must identify Blood Aura ${version} with an upgradeable version code`);
  }
  if (badging.includes('android.permission.QUERY_ALL_PACKAGES')) throw new Error(`${variant} requests visibility of all packages`);
  if (badging.includes('application-debuggable') !== (variant === 'debug')) throw new Error(`${variant} debuggable flag is incorrect`);
  if (!badging.includes("launchable-activity: name='com.bloodaura.app.MainActivity'")) throw new Error(`${variant} has no launcher`);
  return pkg[1];
}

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

function zipEntries(file) {
  return execFileSync('unzip', ['-Z1', file], { encoding: 'utf8' }).trim().split(/\r?\n/);
}

// Debug may use an ARM-only runtime or one with an extra emulator ABI.
// Catch missing transitive Prefab libraries and stale output after removing the AAR.
export function verifyVoicePackaging(variant, abis, entries, archive) {
  const hasRuntime = abi => archive.includes(`prefab/modules/neutts/libs/android.${abi}/libneutts.so`);
  if (archive.length && !hasRuntime('arm64-v8a')) throw new Error('neutts.aar missing arm64-v8a Prefab runtime');
  const asset = file => /^assets\/neutts-(data|licenses)\/.+[^/]$/.test(file);
  const expected = archive.filter(asset);
  for (const abi of abis) {
    if (abi === 'arm64-v8a' || hasRuntime(abi)) expected.push(`lib/${abi}/libbloodaura_neutts.so`);
    if (hasRuntime(abi)) expected.push(`lib/${abi}/libneutts.so`);
    if (archive.includes(`jni/${abi}/libneutts_telemetry.so`)) expected.push(`lib/${abi}/libneutts_telemetry.so`);
  }
  const actual = entries.filter(file => asset(file) || /^lib\/[^/]+\/lib(bloodaura_neutts|neutts|neutts_telemetry)\.so$/.test(file));
  sameFiles(`${variant} voice runtime`, actual, expected);
}

export function verifyApk(variant, apk, lock = readLock(), root = ROOT) {
  const { version } = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'));
  const badging = execFileSync(buildTool('aapt2'), ['dump', 'badging', apk], { encoding: 'utf8' });
  const versionCode = verifyManifest(variant, badging, version);
  execFileSync(buildTool('zipalign'), ['-c', '-P', '16', '4', apk]);
  const entries = zipEntries(apk);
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
  const aar = join(root, 'android/native-neutts/libs/neutts.aar');
  verifyVoicePackaging(variant, abis, entries, existsSync(aar) ? zipEntries(aar) : []);
  for (const abi of abis) {
    const prefix = `lib/${abi}/`;
    const required = ['libbloodxr_host.so', 'libopenxr_loader.so', 'libc++_shared.so'];
    for (const lib of required) {
      if (!libs.includes(prefix + lib)) throw new Error(`${variant} missing ${prefix + lib}`);
    }
    sameFiles(`${variant} ${abi} worlds`, libs.filter(file => file.startsWith(prefix + 'libworld_')),
      WORLDS.map(({ id }) => prefix + libraryName(id)));
    const hashes = new Map(WORLDS.map(({ id }) => [prefix + libraryName(id), lock.worlds[id].libraries[abi]]));
    for (const file of libs.filter(file => file.startsWith(prefix))) {
      const bytes = execFileSync('unzip', ['-p', apk, file], { maxBuffer: 128 * 1024 * 1024 });
      verifyNativeLibrary(bytes, file);
      if (hashes.has(file) && digest(bytes) !== hashes.get(file)) throw new Error(`${variant} stale library: ${file}`);
    }
  }
  return versionCode;
}

export function verifyRelease(root = ROOT) {
  const problems = check(root);
  if (problems.length) throw new Error(problems.join('\n'));
  verifyWeb(root);
  const lock = readLock(root);
  let debugCode;
  for (const variant of ['debug', 'release']) {
    const dir = join(root, 'android/app/build/outputs/apk', variant);
    const files = readdirSync(dir).filter(file => file.endsWith('.apk'));
    if (files.length !== 1) throw new Error(`Expected one ${variant} APK, found ${files.length}`);
    const apk = join(dir, files[0]);
    const code = verifyApk(variant, apk, lock, root);
    if (variant === 'debug') debugCode = code;
    else if (code !== debugCode) throw new Error('Debug and release APK version codes differ');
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
