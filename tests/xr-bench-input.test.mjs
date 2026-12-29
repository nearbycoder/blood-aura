import test from 'node:test';
import assert from 'node:assert/strict';
import * as abi from '../site/xr/host/abi.js';
import { writeFrameInput } from '../site/js/xr-bench-input.js';

test('benchmark input advertises two eyes centred on the moving head with 64 mm spacing', () => {
  const input = new Float32Array(abi.IN_WORDS);
  for (const t of [0, 0.65, 2.5, 5.8, 12]) {
    writeFrameInput({ input }, t, 120);
    assert.equal(input[abi.IN_VIEW_COUNT], 2);
    const [hx, hy, hz, qx, qy, qz, qw] = input.subarray(abi.IN_HEAD, abi.IN_HEAD + 7);
    // World-space right vector rotated by the reported head quaternion.
    const dx = 1 - 2 * (qy * qy + qz * qz);
    const dy = 2 * (qx * qy + qz * qw);
    const dz = 2 * (qx * qz - qy * qw);
    for (const eye of [0, 1]) {
      const offset = (eye === 0 ? -1 : 1) * 0.032;
      const at = abi.IN_VIEWS + eye * abi.VIEW_STRIDE;
      const v = input.subarray(at, at + 16);
      for (const row of [0, 1, 2]) {
        const projected = v[row] * (hx + offset * dx) + v[4 + row] * (hy + offset * dy)
          + v[8 + row] * (hz + offset * dz) + v[12 + row];
        assert.ok(Math.abs(projected) < 1e-6, `eye ${eye} axis ${row} at time ${t}`);
      }
      assert.ok(input[at + 16] > 0, 'each eye also receives a projection matrix');
    }
  }
});
