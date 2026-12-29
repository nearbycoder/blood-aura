import test from 'node:test';
import assert from 'node:assert/strict';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { compareFrame } from '../tools/compare-xr-builds.mjs';

function frame() {
  const out = new Uint32Array(abi.OUT_WORDS);
  out[abi.OUT_DRAWS] = out[abi.OUT_INSTANCES] = out[abi.OUT_EVENTS] = 1;
  const events = new Uint32Array(abi.EVENT_STRIDE);
  events[0] = abi.EVENT_SOUND;
  return {
    out, events, draws: new Uint32Array(abi.DRAW_STRIDE),
    env: new Float32Array(8), inst: new Float32Array(abi.INSTANCE_STRIDE),
  };
}

test('compiler comparison accepts small floating-point differences in transforms, aim distances and sound positions', () => {
  const a = frame(), b = frame();
  b.inst[0] = 0.000002;
  new Float32Array(a.out.buffer)[abi.OUT_POINTED] = 2;
  new Float32Array(b.out.buffer)[abi.OUT_POINTED] = 2.0000002;
  new Float32Array(b.events.buffer)[4] = 0.000001;
  const result = compareFrame(a, b);
  assert.equal(result.inst, b.inst[0]);
  assert.ok(result.events > 0);
  assert.ok(result.out > 0);
});

test('comparison rejects different hits, colours, event IDs, geometry, invalid values and excessive motion', () => {
  for (const change of [
    b => { b.out[abi.OUT_POINTED] = 1; },
    b => { new Uint32Array(b.inst.buffer)[3] = 1; },
    b => { b.events[1] = 1; },
    b => { b.draws[1] = 1; },
    b => { b.out[abi.OUT_INSTANCES] = 0; },
    b => { b.inst[1] = NaN; },
    b => { b.inst[8] = 0.003; },
    b => { b.env[1] = 0.3; },
  ]) {
    const a = frame(), b = frame();
    change(b);
    assert.throws(() => compareFrame(a, b), /changed/);
  }
});
