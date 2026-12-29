#!/usr/bin/env node
// Replay a known-good build against the checked-in worlds after a compiler or engine update.
// Usage: node tools/compare-xr-builds.mjs /path/to/previous/site/xr
import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { BUNDLED_XR_WORLDS } from '../site/js/protocol-data.js';
import * as abi from '../vendor/blood-xr/host/abi.js';
import { Experience } from '../vendor/blood-xr/host/core.js';
import { writeFrameInput } from '../site/js/xr-bench-input.js';

// World transforms are single-precision. Allow small absolute rounding differences only
// in continuous fields. Packed colours, IDs, counts, commands and hit/miss stay exact.
const EPSILON = 1e-5;
const FRAMES = 1200;
const current = fileURLToPath(new URL('../site/xr', import.meta.url));

function floatField(key, i, frame) {
  if (key === 'inst') return i % abi.INSTANCE_STRIDE !== 3;
  if (key === 'out') return i === abi.OUT_POINTED;
  if (key !== 'events') return false;
  const field = i % abi.EVENT_STRIDE;
  return frame.events[i - field] === abi.EVENT_SOUND && field >= 4 && field <= 6;
}

export function compareFrame(a, b) {
  const max = {};
  const arrays = {
    out: abi.OUT_WORDS, env: a.env.length,
    draws: a.out[abi.OUT_DRAWS] * abi.DRAW_STRIDE,
    inst: a.out[abi.OUT_INSTANCES] * abi.INSTANCE_STRIDE,
    events: a.out[abi.OUT_EVENTS] * abi.EVENT_STRIDE,
  };
  for (const [key, count] of Object.entries(arrays)) {
    const bytes = frame => Buffer.from(frame[key].buffer, frame[key].byteOffset, count * 4);
    const before = bytes(a);
    const after = bytes(b);
    if (before.equals(after)) continue;
    for (let i = 0; i < count; i++) {
      const at = i * 4;
      if (before.readUInt32LE(at) === after.readUInt32LE(at)) continue;
      const left = before.readFloatLE(at);
      const right = after.readFloatLE(at);
      const delta = Math.abs(left - right);
      if (!floatField(key, i, a) || !Number.isFinite(delta) || delta > EPSILON ||
          (key === 'out' && (left > 0) !== (right > 0))) {
        throw new Error(`${key}[${i}] changed from 0x${before.readUInt32LE(at).toString(16)} to 0x${after.readUInt32LE(at).toString(16)}`);
      }
      max[key] = Math.max(max[key] ?? 0, delta);
    }
  }
  return max;
}

function step(x, i) {
  // Exercise the five spatial modes and four cinema environments.
  if (x.e.aura_command && i % (FRAMES / 5) === 0) {
    const mode = i / (FRAMES / 5);
    if (x.e.aura_command(x.h, 0, mode, 0, 0, 0, 0)) throw new Error(`Cannot switch to mode ${mode}`);
  }
  if (x.e.cinema_command && i % (FRAMES / 4) === 0) {
    const environment = i / (FRAMES / 4);
    if (x.e.cinema_command(x.h, 2, environment)) throw new Error(`Cannot switch to environment ${environment}`);
  }
  writeFrameInput(x, i / x.targetHz, x.targetHz);
  x.frame();
}

async function compareWorld(previous, id) {
  const worlds = [];
  const max = {};
  let frame = 0;
  try {
    for (const directory of [previous, current]) {
      worlds.push(await Experience.load(readFileSync(join(directory, id + '.wasm'))));
    }
    if (worlds[0].targetHz !== worlds[1].targetHz) throw new Error('Refresh target changed');
    for (; frame < FRAMES; frame++) {
      for (const x of worlds) step(x, frame);
      const delta = compareFrame(...worlds);
      for (const [key, value] of Object.entries(delta)) max[key] = Math.max(max[key] ?? 0, value);
    }
    return { id, frames: frame, maxAbsoluteDelta: max };
  } catch (error) {
    throw new Error(`${id}, frame ${frame}: ${error.message}`, { cause: error });
  } finally {
    for (const x of worlds) x.free();
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const previous = process.argv[2];
  if (!previous || previous === '--help') {
    console.log('Usage: node tools/compare-xr-builds.mjs /path/to/previous/site/xr');
    if (!previous) process.exitCode = 1;
  } else {
    for (const { id } of BUNDLED_XR_WORLDS) console.log(JSON.stringify(await compareWorld(previous, id)));
  }
}
