// Use the same host, headset input and modes as the CLI. A batch spans several
// updates so a browser's reduced timer precision cannot turn a fast frame into 0.
import { Experience } from '../xr/host/core.js';
import { OUT_DRAWS, OUT_INSTANCES } from '../xr/host/abi.js';
import { writeFrameInput } from './xr-bench-input.js';

function measure(world, entry, samples, now, signal) {
  const hz = world.targetHz;
  if (!Number.isFinite(hz) || hz <= 0) throw new Error(`Invalid refresh target for ${entry.id}.`);
  if (hz !== entry.targetHz) throw new Error(`Unexpected refresh target for ${entry.id}.`);
  let frame = 0;
  function step() {
    writeFrameInput(world, frame++ / hz, hz);
    world.frame();
  }
  for (let i = 0; i < 120; i++) step();
  const warmBytes = world.e.memory.buffer.byteLength;
  const { aura_command, cinema_command } = world.e;
  const modes = aura_command ? 5 : cinema_command ? 4 : 1;

  for (let batchSize = 32; batchSize <= 512; batchSize *= 2) {
    const timings = [];
    let minDraws = Infinity, minInstances = Infinity, lastMode = -1;
    for (let sample = 0; sample < samples; sample++) {
      signal?.throwIfAborted();
      const mode = Math.floor(sample * modes / samples);
      if (mode !== lastMode) {
        const code = aura_command ? aura_command(world.h, 0, mode, 0, 0, 0, 0) : cinema_command?.(world.h, 2, mode);
        if (code) throw new Error(`Cannot switch ${entry.id} to mode ${mode}.`);
        lastMode = mode;
      }
      const start = now();
      let draws = Infinity, instances = Infinity;
      for (let i = 0; i < batchSize; i++) {
        step();
        // Read the fresh views on every frame: growing memory detaches old ones,
        // and the CLI rejects any frame that renders nothing, not just the last.
        const out = world.out;
        const frameDraws = out[OUT_DRAWS];
        const frameInstances = out[OUT_INSTANCES];
        if (!frameDraws || !frameInstances) throw new Error(`No scene output from ${entry.id}.`);
        if (frameDraws < draws) draws = frameDraws;
        if (frameInstances < instances) instances = frameInstances;
      }
      const elapsed = now() - start;
      if (!Number.isFinite(elapsed) || elapsed < 0) throw new Error('The device clock is unreliable.');
      if (elapsed === 0) break;
      timings.push(elapsed * 1000 / batchSize);
      if (draws < minDraws) minDraws = draws;
      if (instances < minInstances) minInstances = instances;
    }
    if (timings.length !== samples) continue;
    timings.sort((a, b) => a - b);
    return {
      id: entry.id, name: entry.name, targetHz: hz, measured: true,
      frames: samples * batchSize, batchSize, samples, minDraws, minInstances,
      pageGrowth: (world.e.memory.buffer.byteLength - warmBytes) / 65536,
      meanUs: Number((timings.reduce((sum, us) => sum + us, 0) / samples).toFixed(2)),
      p99Us: Number(timings[Math.ceil(0.99 * samples) - 1].toFixed(2)),
    };
  }
  throw new Error('The device clock is too coarse to time these updates.');
}

export async function measureWorlds(entries, options = {}) {
  if (!Array.isArray(entries)) throw new Error('Invalid world identifier.');
  for (const entry of entries) {
    if (!entry || typeof entry !== 'object' || typeof entry.id !== 'string' || !/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(entry.id)) {
      throw new Error('Invalid world identifier.');
    }
  }
  const { signal, fetch = globalThis.fetch, now = () => performance.now(), onProgress } = options;
  const samples = Number.isInteger(options.samples) && options.samples >= 5 && options.samples <= 240 ? options.samples : 100;
  const results = [];
  for (const entry of entries) {
    signal?.throwIfAborted();
    const url = new URL(`../xr/${entry.id}.wasm`, import.meta.url);
    const response = await fetch(url, { signal, redirect: 'error' });
    const world = await Experience.load(response);
    try {
      signal?.throwIfAborted();
      results.push(measure(world, entry, samples, now, signal));
    } finally {
      world.free();
    }
    onProgress?.(results.length);
  }
  return results;
}

if (typeof DedicatedWorkerGlobalScope !== 'undefined' && self instanceof DedicatedWorkerGlobalScope) {
  self.onmessage = async ({ data } = {}) => {
    try {
      const results = await measureWorlds(data?.entries, {
        samples: data?.samples, onProgress: completed => self.postMessage({ completed }),
      });
      self.postMessage({ results });
    } catch (error) {
      self.postMessage({ error: error?.message || String(error) });
    }
  };
}
