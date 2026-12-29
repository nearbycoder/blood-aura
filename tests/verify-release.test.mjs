// Release APK checks must reject native libraries whose loadable segments are
// truncated or point past the packaged file, even when the ELF and program
// headers themselves look valid.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { ROOT, WORLDS, libraryName, libraryPath } from '../tools/android-worlds.mjs';
import { verifyNativeLibrary, verifyVoicePackaging } from '../tools/verify-release.mjs';

const world = WORLDS[0];
const abi = 'arm64-v8a';
const file = `lib/${abi}/${libraryName(world.id)}`;
const validBytes = () => readFileSync(path.join(ROOT, libraryPath(world.id, abi)));

test('voice packaging follows the optional Prefab ABIs, support files and notices', () => {
  const x86 = 'x86_64';
  const prefab = arch => `prefab/modules/neutts/libs/android.${arch}/libneutts.so`;
  const bridge = arch => `lib/${arch}/libbloodaura_neutts.so`;
  const runtime = arch => `lib/${arch}/libneutts.so`;
  const support = ['assets/neutts-data/base/acronyms.txt', 'assets/neutts-licenses/LICENSE'];
  const aar = [prefab(abi), ...support, 'jni/arm64-v8a/libneutts_telemetry.so'];
  const arm = [bridge(abi), runtime(abi), ...support, 'lib/arm64-v8a/libneutts_telemetry.so'];
  const dual = [...aar, prefab(x86)];
  const debug = [...arm, bridge(x86), runtime(x86)];

  verifyVoicePackaging('debug', [abi, x86], [bridge(abi)], []);
  verifyVoicePackaging('debug', [abi, x86], arm, aar);
  verifyVoicePackaging('release', [abi], arm, dual);
  verifyVoicePackaging('debug', [abi, x86], debug, dual);
  for (const missing of debug) {
    assert.throws(() => verifyVoicePackaging('debug', [abi, x86], debug.filter(f => f !== missing), dual),
      error => error.message.includes(missing), missing);
  }
  assert.throws(() => verifyVoicePackaging('release', [abi], arm, []), /unexpected.*libneutts\.so/);
  assert.throws(() => verifyVoicePackaging('debug', [abi, x86], debug, [prefab(x86)]), /arm64-v8a/);
});

function loadHeaders(bytes) {
  const start = Number(bytes.readBigUInt64LE(32));
  const size = bytes.readUInt16LE(54);
  const count = bytes.readUInt16LE(56);
  return Array.from({ length: count }, (_, i) => start + i * size)
    .filter((header) => bytes.readUInt32LE(header) === 1);
}

test('release checks reject a native library truncated after its program headers', () => {
  const bytes = validBytes();
  const headerEnd = Number(bytes.readBigUInt64LE(32)) +
    bytes.readUInt16LE(54) * bytes.readUInt16LE(56);
  assert.doesNotThrow(() => verifyNativeLibrary(bytes, file));
  assert.ok(headerEnd < bytes.length, 'fixture should truncate after the headers');
  assert.throws(
    () => verifyNativeLibrary(bytes.subarray(0, headerEnd), file),
    /exceeds file bounds/,
  );
});

test('release checks reject a PT_LOAD segment that extends past the end of the file', () => {
  const bytes = Buffer.from(validBytes());
  const [load] = loadHeaders(bytes);
  const alignedOffset = BigInt(bytes.length - (bytes.length % 16384));
  bytes.writeBigUInt64LE(alignedOffset, load + 8);
  bytes.writeBigUInt64LE(alignedOffset, load + 16);
  bytes.writeBigUInt64LE(BigInt(bytes.length), load + 32);
  bytes.writeBigUInt64LE(BigInt(bytes.length), load + 40);
  assert.throws(() => verifyNativeLibrary(bytes, file), /exceeds file bounds/);
});
