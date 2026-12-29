// Focused lifecycle tests for AuraSpatialAudio using fake Web Audio nodes.
// No real timers, no browser, no audio output.

import test from 'node:test';
import assert from 'node:assert/strict';

import { AuraSpatialAudio, createSpatialAudio, connectSpatialAudio } from '../site/js/spatial-audio.js';

function makeParam(initial = 0) {
  return {
    value: initial,
    setValueAtTime(v) { this.value = v; },
    exponentialRampToValueAtTime(v) { this.value = v; },
    linearRampToValueAtTime(v) { this.value = v; },
    setTargetAtTime(v) { this.value = v; },
  };
}

function makeNode(kind, extra = {}) {
  return {
    kind,
    connections: [],
    connect(dest) {
      this.connections.push(dest);
      return dest;
    },
    disconnect() {
      this.connections = [];
    },
    ...extra,
  };
}

function makeFakeContext(overrides = {}) {
  const created = {
    oscillators: [],
    noiseSources: [],
    gain: [],
    biquad: [],
    panner: [],
    stereo: [],
    compressor: [],
  };
  const ctx = {
    currentTime: 0,
    sampleRate: 48000,
    state: 'running',
    destination: makeNode('destination'),
    created,
    resumeCalls: 0,
    closeCalls: 0,
    listener: {
      setPosition() {},
      setOrientation() {},
    },
    createGain() {
      const node = makeNode('gain', { gain: makeParam(1) });
      created.gain.push(node);
      return node;
    },
    createOscillator() {
      const node = makeNode('oscillator', {
        type: 'sine',
        frequency: makeParam(440),
        detune: makeParam(0),
        onended: null,
        startedAt: null,
        stoppedAt: null,
        start(t) { this.startedAt = t; },
        stop(t) { this.stoppedAt = t; },
        end() { this.onended?.(); },
      });
      created.oscillators.push(node);
      return node;
    },
    createBiquadFilter() {
      const node = makeNode('biquad', {
        type: 'lowpass',
        frequency: makeParam(350),
        Q: makeParam(1),
        gain: makeParam(0),
      });
      created.biquad.push(node);
      return node;
    },
    createPanner() {
      const node = makeNode('panner', {
        panningModel: 'equalpower',
        distanceModel: 'inverse',
        refDistance: 1,
        maxDistance: 10000,
        rolloffFactor: 1,
        positionX: makeParam(0),
        positionY: makeParam(0),
        positionZ: makeParam(0),
      });
      created.panner.push(node);
      return node;
    },
    createStereoPanner() {
      const node = makeNode('stereoPanner', { pan: makeParam(0) });
      created.stereo.push(node);
      return node;
    },
    createBuffer(channels, length, sampleRate) {
      const data = new Float32Array(length);
      return { channels, length, sampleRate, getChannelData() { return data; } };
    },
    createBufferSource() {
      const node = makeNode('bufferSource', {
        buffer: null,
        loop: false,
        onended: null,
        startedAt: null,
        stoppedAt: null,
        start(t) { this.startedAt = t; },
        stop(t) { this.stoppedAt = t; },
        end() { this.onended?.(); },
      });
      created.noiseSources.push(node);
      return node;
    },
    createDynamicsCompressor() {
      const node = makeNode('compressor', {
        threshold: makeParam(-24),
        knee: makeParam(30),
        ratio: makeParam(12),
        attack: makeParam(0.003),
        release: makeParam(0.25),
      });
      created.compressor.push(node);
      return node;
    },
    resume() {
      this.resumeCalls += 1;
      this.state = 'running';
      return Promise.resolve();
    },
    close() {
      this.closeCalls += 1;
      this.state = 'closed';
      return Promise.resolve();
    },
    ...overrides,
  };
  return ctx;
}

const allVoices = (ctx) => [...ctx.created.oscillators, ...ctx.created.noiseSources];

async function flushMicrotasks() {
  for (let i = 0; i < 6; i += 1) await Promise.resolve();
}

test('spatial output bus disconnects only after its last voice ends', () => {
  const ctx = makeFakeContext();
  const audio = createSpatialAudio({ audioContext: ctx });

  assert.equal(audio.playGlassTap({ x: 1, y: 0, z: 2 }), true);
  const bus = ctx.created.panner.at(-1);
  assert.deepEqual(bus.connections, [audio._master]);
  const voices = allVoices(ctx);
  assert.equal(voices.length, 4);

  for (let i = 0; i < voices.length - 1; i += 1) voices[i].end();
  assert.equal(audio.activeVoiceCount, 1);
  assert.deepEqual(bus.connections, [audio._master], 'bus stays connected while a voice is live');

  voices.at(-1).end();
  assert.equal(audio.activeVoiceCount, 0);
  assert.deepEqual(bus.connections, [], 'bus is released when the final voice ends');

  // Per-voice gain/filter chains are released too; only the master remains.
  for (const gain of ctx.created.gain.slice(1)) {
    assert.deepEqual(gain.connections, []);
  }
  for (const filter of ctx.created.biquad.slice(4)) {
    assert.deepEqual(filter.connections, []);
  }
});

test('released voices are idempotent and repeated cues do not leak panners', () => {
  const ctx = makeFakeContext();
  const audio = createSpatialAudio({ audioContext: ctx });

  for (let i = 0; i < 5; i += 1) {
    assert.equal(audio.playPinchGrab({ x: 1, y: 0, z: 1 }), true);
  }
  assert.equal(ctx.created.panner.length, 5);
  assert.equal(audio.activeVoiceCount, 15);

  for (const voice of allVoices(ctx)) {
    voice.end();
    voice.end(); // A second ended event must not double-release the shared bus.
  }
  assert.equal(audio.activeVoiceCount, 0);
  for (const panner of ctx.created.panner) {
    assert.deepEqual(panner.connections, []);
  }
  for (const gain of ctx.created.gain.slice(1)) {
    assert.deepEqual(gain.connections, []);
  }
});

test('stereo fallback bus is also disconnected after playback ends', () => {
  const ctx = makeFakeContext({ createPanner: undefined });
  const audio = createSpatialAudio({ audioContext: ctx });
  assert.equal(audio.playGlassTap({ x: 2, y: 0, z: 1 }), true);
  const bus = ctx.created.stereo[0];
  assert.deepEqual(bus.connections, [audio._master]);
  for (const voice of allVoices(ctx)) voice.end();
  assert.deepEqual(bus.connections, []);
  assert.equal(audio.activeVoiceCount, 0);
});

test('suspended context retries resume after a rejected attempt without duplicate in-flight calls', async () => {
  let rejectResume;
  let resumeCalls = 0;
  const ctx = makeFakeContext({
    state: 'suspended',
    resume() {
      resumeCalls += 1;
      this.resumeCalls += 1;
      if (resumeCalls === 1) {
        return new Promise((resolve, reject) => {
          rejectResume = reject;
        });
      }
      this.state = 'running';
      return Promise.resolve();
    },
  });
  const audio = createSpatialAudio({ audioContext: ctx });

  assert.equal(audio.playGlassTap(), true);
  assert.equal(resumeCalls, 1);
  // A second cue while resume is in flight reuses the same promise/call.
  assert.equal(audio.playGlassTap(), true);
  assert.equal(resumeCalls, 1);

  rejectResume(new Error('autoplay blocked'));
  await flushMicrotasks();
  assert.equal(ctx.state, 'suspended');

  // The next playback attempt retries resume (early-return graph path).
  assert.equal(audio.playGlassTap(), true);
  assert.equal(resumeCalls, 2);
  await flushMicrotasks();
  assert.equal(ctx.state, 'running');
});

test('unlock resumes once, not twice, and reports stale completion after dispose', async () => {
  let resolveResume;
  let resumeCalls = 0;
  const ctx = makeFakeContext({
    state: 'suspended',
    resume() {
      resumeCalls += 1;
      return new Promise((resolve) => {
        resolveResume = () => {
          ctx.state = 'running';
          resolve();
        };
      });
    },
  });
  const audio = createSpatialAudio({ audioContext: ctx });

  const unlocking = audio.unlock();
  assert.equal(resumeCalls, 1, 'unlock must not trigger a second ctx.resume()');
  audio.dispose();
  resolveResume();
  assert.equal(await unlocking, false, 'a stale unlock must not report success after dispose');
});

test('unlock on an already running context does not call resume', async () => {
  let resumeCalls = 0;
  const ctx = makeFakeContext({
    resume() {
      resumeCalls += 1;
      return Promise.resolve();
    },
  });
  const audio = createSpatialAudio({ audioContext: ctx });
  assert.equal(await audio.unlock(), true);
  assert.equal(resumeCalls, 0);
});

test('closed context is a safe no-op and clears active voices', async () => {
  const ctx = makeFakeContext();
  const audio = createSpatialAudio({ audioContext: ctx });
  assert.equal(audio.playGlassTap(), true);
  const panner = ctx.created.panner.at(-1);
  assert.deepEqual(panner.connections, [audio._master]);
  const voiceCount = allVoices(ctx).length;

  ctx.state = 'closed';
  assert.equal(audio.playGlassTap(), false);
  assert.equal(audio.activeVoiceCount, 0);
  assert.equal(allVoices(ctx).length, voiceCount, 'no new voices are scheduled on a closed context');
  assert.deepEqual(panner.connections, []);
  assert.equal(await audio.unlock(), false);
});

test('failed graph construction disconnects partial nodes and can be retried', () => {
  let failBiquad = true;
  const ctx = makeFakeContext({
    createBiquadFilter() {
      if (failBiquad) {
        failBiquad = false;
        throw new Error('node creation failed');
      }
      const node = makeNode('biquad', {
        type: 'lowpass',
        frequency: makeParam(350),
        Q: makeParam(1),
        gain: makeParam(0),
      });
      this.created.biquad.push(node);
      return node;
    },
  });
  const audio = createSpatialAudio({ audioContext: ctx });

  assert.equal(audio.playGlassTap(), false);
  assert.equal(ctx.created.gain.length, 1);
  assert.deepEqual(ctx.created.gain[0].connections, [], 'failed master node is disconnected');
  assert.deepEqual(ctx.created.compressor[0].connections, [], 'failed compressor is disconnected');
  assert.equal(audio.activeVoiceCount, 0);

  assert.equal(audio.playGlassTap(), true);
  assert.equal(ctx.created.gain.length, 6, 'new master + 4 new voice gains; old master was not reused');
  assert.deepEqual(ctx.created.gain[0].connections, []);
  assert.equal(audio.activeVoiceCount, 4);
});

test('dispose releases active voices, buses, graph nodes and listeners', () => {
  const ctx = makeFakeContext();
  const audio = createSpatialAudio({ audioContext: ctx });
  assert.equal(audio.playModeShift('imax_cinema'), true);
  const panner = ctx.created.panner.at(-1);
  assert.equal(audio.activeVoiceCount, 3);

  audio.dispose();
  assert.equal(audio.activeVoiceCount, 0);
  assert.deepEqual(panner.connections, []);
  for (const pannerNode of ctx.created.panner) assert.deepEqual(pannerNode.connections, []);
  for (const voice of allVoices(ctx)) {
    assert.ok(voice.stoppedAt !== null);
    assert.equal(voice.onended, null);
    assert.deepEqual(voice.connections, []);
  }
  for (const gain of ctx.created.gain.slice(1)) assert.deepEqual(gain.connections, []);
  for (const filter of ctx.created.biquad) assert.deepEqual(filter.connections, []);
  for (const compressor of ctx.created.compressor) assert.deepEqual(compressor.connections, []);
  assert.equal(audio._noiseBuffer, null);
});

test('connectSpatialAudio attach is idempotent, removable and disposed with audio', () => {
  const listeners = new Set();
  const world = {
    audio: { volumePercent: 70, muted: false, eqPreset: 'bose_spatial', spatialAnchorAudio: true },
    windows: [],
    focusId: null,
    mode: 'command_center',
    dimming: 0,
    subscribe(fn) {
      listeners.add(fn);
      return () => listeners.delete(fn);
    },
    emit(event) {
      for (const fn of [...listeners]) fn(event);
    },
  };
  const positions = [];
  const audio = createSpatialAudio();
  audio.playGlassTap = (position) => { positions.push(position); return true; };
  const open = { type: 'command', ok: true, name: 'open_app', args: {} };

  const disconnectA = connectSpatialAudio(world, audio);
  const disconnectB = connectSpatialAudio(world, audio);
  assert.equal(disconnectA, disconnectB);
  assert.equal(listeners.size, 1);
  world.emit(open);
  assert.equal(positions.length, 1);

  disconnectA();
  disconnectA();
  assert.equal(listeners.size, 0);
  world.emit(open);
  assert.equal(positions.length, 1);

  // Re-attaching after an explicit disconnect works again.
  const reconnect = connectSpatialAudio(world, audio);
  assert.equal(listeners.size, 1);
  world.emit(open);
  assert.equal(positions.length, 2);

  // Disposing the engine detaches world subscriptions so it can be collected.
  audio.dispose();
  assert.equal(listeners.size, 0);
  world.emit(open);
  assert.equal(positions.length, 2);
  reconnect();
  const noop = connectSpatialAudio(world, audio);
  assert.equal(typeof noop, 'function');
  assert.equal(listeners.size, 0);
  noop();
});

test('unlock reports a rejected or interrupted resume and retries once on the next gesture', async () => {
  for (const reason of ['throw', 'reject', 'interrupted']) {
    let attempts = 0;
    const ctx = makeFakeContext({
      state: 'suspended',
      resume() {
        attempts++;
        if (attempts === 1) {
          if (reason === 'throw') throw new Error('blocked');
          if (reason === 'reject') return Promise.reject(new Error('blocked'));
          this.state = 'interrupted';
          return Promise.resolve();
        }
        this.state = 'running';
        return Promise.resolve();
      },
    });
    const audio = createSpatialAudio({ audioContext: ctx });
    assert.equal(await audio.unlock(), false, reason);
    assert.equal(attempts, 1, reason);
    assert.equal(await audio.unlock(), true);
    assert.equal(attempts, 2);
    audio.dispose();
  }
});

test('dispose settles an unlock even when the browser leaves resume pending', async () => {
  const ctx = makeFakeContext({ state: 'suspended', resume: () => new Promise(() => {}) });
  const audio = createSpatialAudio({ audioContext: ctx });
  const pending = audio.unlock();
  audio.dispose();
  assert.equal(await Promise.race([pending, new Promise(resolve => setImmediate(() => resolve('pending')))]), false);
  assert.equal(ctx.state, 'suspended');
});

test('a suspended tab retains only the latest cue and mute drops the backlog', () => {
  const ctx = makeFakeContext({state: 'suspended', resume: () => new Promise(() => {})});
  const audio = createSpatialAudio({ audioContext: ctx });
  audio.playGlassTap();
  const first = audio.activeVoiceCount;
  assert.ok(first > 0);
  for (let i = 0; i < 100; i++) audio.playGlassTap();
  assert.equal(audio.activeVoiceCount, first);
  assert.equal(ctx.created.panner.filter(node => node.connections.length).length, 1);
  audio.mute();
  assert.equal(audio.activeVoiceCount, 0);
  assert.ok(allVoices(ctx).every(node => !node.connections.length));
  assert.equal(audio.playGlassTap(), false);
  audio.dispose();
});

test('rapid shortcuts bound simultaneous sources and release the oldest panners first', () => {
  const ctx = makeFakeContext();
  const audio = createSpatialAudio({ audioContext: ctx });
  for (let i = 0; i < 100; i++) audio.playGlassTap();
  assert.equal(audio.activeVoiceCount, 64);
  assert.equal(ctx.created.panner[0].connections.length, 0);
  assert.equal(ctx.created.panner.at(-1).connections.length, 1);
  assert.equal(allVoices(ctx).filter(node => node.connections.length).length, 64);
  for (const source of allVoices(ctx)) source.end();
  assert.equal(audio.activeVoiceCount, 0);
  assert.ok(ctx.created.panner.every(node => !node.connections.length));
  audio.dispose();
});
