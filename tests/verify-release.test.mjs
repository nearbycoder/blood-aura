// Release APK checks must reject native libraries whose loadable segments are
// truncated or point past the packaged file, even when the ELF and program
// headers themselves look valid.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { ROOT, WORLDS, libraryName, libraryPath } from '../tools/android-worlds.mjs';
import { verifyNativeLibrary } from '../tools/verify-release.mjs';

const world = WORLDS[0];
const abi = 'arm64-v8a';
const file = `lib/${abi}/${libraryName(world.id)}`;
const validBytes = () => readFileSync(path.join(ROOT, libraryPath(world.id, abi)));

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
