// A fresh instance on every visit can hide a leak in the exported world destructor.
// Keep the WebAssembly instance and its allocator alive while replacing just the world.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { CFG_WORDS } from '../vendor/blood-xr/host/abi.js';
import { WORLDS } from '../tools/android-worlds.mjs';

for (const id of [...WORLDS.map(w => w.id), 'dist/menu']) {
  test(id + ' reuses storage when a world is closed and reopened', async () => {
    const bytes = readFileSync(new URL('../site/xr/' + id + '.wasm', import.meta.url));
    const { instance } = await WebAssembly.instantiate(bytes);
    const e = instance.exports;
    e.__wasm_call_ctors?.();
    const config = e.blood_alloc(CFG_WORDS * 4, 16) >>> 0;
    function visit() {
      const handle = e.bxr_boot(config, CFG_WORDS);
      assert.notEqual(handle, 0n);
      e.bxr_free(handle);
    }
    try {
      for (let i = 0; i < 16; i++) visit();
      const size = e.memory.buffer.byteLength;
      for (let i = 0; i < 32; i++) visit();
      assert.equal(e.memory.buffer.byteLength, size, 'Closing the world must release its backing storage');
    } finally {
      e.blood_free(config, CFG_WORDS * 4);
    }
  });
}
