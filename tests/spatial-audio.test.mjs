// Blood Aura — Zero-dependency procedural Web Audio spatial sound engine tests.
// Runs in headless Node with no browser and no AudioContext.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { execFileSync } from 'node:child_process';

import {
  AuraSpatialAudio,
  createSpatialAudio,
  eqFilterSpecForPreset,
  panCoordinatesFromWindow,
  EQ_PRESET_IDS,
  EQ_FILTER_SPECS,
} from '../site/js/spatial-audio.js';

const SOURCE_PATH = resolve('site/js/spatial-audio.js');
const source = readFileSync(SOURCE_PATH, 'utf8');

/** Minimal AudioParam double that records scheduled automation. */
function makeParam(initial = 0) {
  return {
    value: initial,
    events: [],
    setValueAtTime(v, t) {
      this.value = v;
      this.events.push(['set', v, t]);
    },
    exponentialRampToValueAtTime(v, t) {
      this.value = v;
      this.events.push(['exp', v, t]);
    },
    linearRampToValueAtTime(v, t) {
      this.value = v;
      this.events.push(['lin', v, t]);
    },
    setTargetAtTime(v, t, tc) {
      this.value = v;
      this.events.push(['target', v, t, tc]);
    },
  };
}

function makeNode(type, props = {}) {
  return {
    kind: type,
    connections: [],
    connect(dest) {
      this.connections.push(dest);
      return dest;
    },
    disconnect() {
      this.connections = [];
    },
    ...props,
  };
}

/** Minimal Web Audio context double to exercise every synthesis path. */
function makeMockAudioContext() {
  const created = { oscillators: [], noiseSources: [], gain: [], biquad: [], panner: [], stereo: [] };
  const ctx = {
    currentTime: 0,
    sampleRate: 48000,
    state: 'running',
    destination: makeNode('destination'),
    created,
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
        startedAt: null,
        stoppedAt: null,
        start(t) { this.startedAt = t; },
        stop(t) { this.stoppedAt = t; },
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
      return {
        channels,
        length,
        sampleRate,
        getChannelData() { return data; },
      };
    },
    createBufferSource() {
      const node = makeNode('bufferSource', {
        buffer: null,
        loop: false,
        startedAt: null,
        stoppedAt: null,
        start(t) { this.startedAt = t; },
        stop(t) { this.stoppedAt = t; },
      });
      created.noiseSources.push(node);
      return node;
    },
    createDynamicsCompressor() {
      return makeNode('compressor', {
        threshold: makeParam(-24),
        knee: makeParam(30),
        ratio: makeParam(12),
        attack: makeParam(0.003),
        release: makeParam(0.25),
      });
    },
    resume() { this.state = 'running'; return Promise.resolve(); },
    close() { this.state = 'closed'; return Promise.resolve(); },
  };
  return ctx;
}

test('spatial-audio module has valid syntax and pure exports', () => {
  // Let Node's own parser validate ES module syntax on disk.
  assert.doesNotThrow(() => {
    execFileSync(process.execPath, ['--check', SOURCE_PATH], { stdio: 'pipe' });
  });
  assert.equal(typeof AuraSpatialAudio, 'function');
  assert.equal(typeof createSpatialAudio, 'function');
  assert.equal(typeof eqFilterSpecForPreset, 'function');
  assert.equal(typeof panCoordinatesFromWindow, 'function');
  assert.ok(source.includes('export default AuraSpatialAudio'));
  assert.ok(source.includes("panningModel = 'HRTF'"));
});

test('eqFilterSpecForPreset returns a 4-band BiquadFilter chain for every preset', () => {
  assert.deepEqual([...EQ_PRESET_IDS], [
    'bose_spatial',
    'cinema_bass',
    'gaming_footsteps',
    'voice_clarity',
  ]);
  const validTypes = new Set(['lowshelf', 'highshelf', 'peaking', 'highpass', 'lowpass', 'bandpass', 'notch', 'allpass']);
  for (const preset of EQ_PRESET_IDS) {
    const specs = eqFilterSpecForPreset(preset);
    assert.ok(Array.isArray(specs));
    assert.equal(specs.length, 4, `${preset} should have 4 bands`);
    for (const spec of specs) {
      assert.ok(validTypes.has(spec.type), `invalid filter type ${spec.type}`);
      assert.ok(spec.frequency >= 20 && spec.frequency <= 20000);
      assert.ok(spec.Q > 0 && spec.Q <= 30);
      assert.ok(Number.isFinite(spec.gain));
      assert.ok(Math.abs(spec.gain) <= 12);
    }
  }
  // Each preset has a genuinely distinct curve.
  const signatures = new Set(EQ_PRESET_IDS.map((id) => JSON.stringify(eqFilterSpecForPreset(id))));
  assert.equal(signatures.size, EQ_PRESET_IDS.length);
  // Cinema bass boosts lows; voice clarity cuts mud and lifts presence.
  const cinema = eqFilterSpecForPreset('cinema_bass');
  assert.equal(cinema[0].type, 'lowshelf');
  assert.ok(cinema[0].gain >= 6);
  const voice = eqFilterSpecForPreset('voice_clarity');
  assert.ok(voice.some((s) => s.type === 'highpass'));
  assert.ok(voice.some((s) => s.type === 'peaking' && s.frequency >= 2000 && s.gain > 0));
  const gaming = eqFilterSpecForPreset('gaming_footsteps');
  assert.ok(gaming.some((s) => s.type === 'peaking' && s.frequency >= 1500 && s.gain >= 4));
});

test('eqFilterSpecForPreset falls back to bose_spatial and returns a defensive copy', () => {
  const fallback = eqFilterSpecForPreset('nonexistent_preset');
  assert.deepEqual(fallback, eqFilterSpecForPreset('bose_spatial'));
  assert.deepEqual(eqFilterSpecForPreset(undefined), eqFilterSpecForPreset('bose_spatial'));
  assert.deepEqual(eqFilterSpecForPreset('__proto__'), eqFilterSpecForPreset('bose_spatial'));
  const a = eqFilterSpecForPreset('bose_spatial');
  a[0].gain = 99;
  a.push({ type: 'lowpass', frequency: 100, Q: 1, gain: 0 });
  assert.equal(eqFilterSpecForPreset('bose_spatial').length, 4);
  assert.notEqual(eqFilterSpecForPreset('bose_spatial')[0].gain, 99);
  // Frozen source specs must not be mutated.
  assert.equal(EQ_FILTER_SPECS.bose_spatial.length, 4);
});

test('panCoordinatesFromWindow maps 3D panel positions to azimuth, distance and gain', () => {
  const center = panCoordinatesFromWindow({ x: 0, y: 0, z: 2.5 });
  assert.equal(center.azimuthDeg, 0);
  assert.equal(center.elevationDeg, 0);
  assert.equal(center.pan, 0);
  assert.equal(center.distance, 2.5);
  assert.equal(center.panner.x, 0);
  assert.equal(center.panner.y, 0);
  assert.equal(center.panner.z, -2.5, 'forward panel maps to listener -Z');

  const right = panCoordinatesFromWindow(2.5, 0, 2.5);
  assert.ok(Math.abs(right.azimuthDeg - 45) < 1e-9);
  assert.ok(right.pan > 0);
  assert.ok(Math.abs(right.pan - 0.5) < 1e-9, '45° right maps to +0.5 stereo pan');
});

test('panCoordinatesFromWindow handles left, elevation, behind, defaults and extreme values', () => {
  const left = panCoordinatesFromWindow({ x: -2.5, y: 0, z: 2.5 });
  assert.ok(Math.abs(left.azimuthDeg + 45) < 1e-9);
  assert.ok(Math.abs(left.pan + 0.5) < 1e-9);

  const up = panCoordinatesFromWindow({ x: 0, y: 3, z: 0 });
  assert.equal(up.azimuthDeg, 0);
  assert.ok(Math.abs(up.elevationDeg - 90) < 1e-9);
  assert.equal(up.pan, 0);

  const behind = panCoordinatesFromWindow({ x: 0, y: 0, z: -3 });
  assert.equal(Math.abs(behind.azimuthDeg), 180);
  assert.equal(behind.pan, 0);
  assert.equal(behind.panner.z, 3, 'behind panel maps to listener +Z');

  const backRight = panCoordinatesFromWindow({ x: 3, y: 0, z: -3 });
  assert.ok(Math.abs(backRight.azimuthDeg - 135) < 1e-9);
  assert.ok(Math.abs(backRight.pan - 0.5) < 1e-9, 'rear pan folds toward centre');

  const origin = panCoordinatesFromWindow(0, 0, 0);
  assert.equal(origin.distance, 0);
  assert.equal(origin.azimuthDeg, 0);
  assert.equal(origin.pan, 0);
  assert.equal(origin.gain, 1);
  assert.ok(Number.isFinite(origin.elevationDeg));

  const defaults = panCoordinatesFromWindow();
  assert.equal(defaults.z, 2.5);
  assert.equal(defaults.distance, 2.5);

  const far = panCoordinatesFromWindow({ x: 0, y: 0, z: 500 });
  assert.ok(far.distance <= 20, 'distance clamps at maxDistance');
  assert.ok(far.gain > 0 && far.gain < 1, 'far sounds attenuate but never vanish');
  assert.ok(far.panner.z >= -20);

  const near = panCoordinatesFromWindow({ x: 0, y: 0, z: 0.2 });
  assert.ok(near.gain <= 1 && near.gain > 0);
  assert.ok(near.gain >= panCoordinatesFromWindow({ x: 0, y: 0, z: 6 }).gain, 'inverse distance attenuation');

  const invalid = panCoordinatesFromWindow({ x: NaN, y: 'nope', z: undefined });
  assert.ok(Number.isFinite(invalid.distance));
  assert.ok(Number.isFinite(invalid.pan));
  assert.ok(invalid.z === 2.5);
});

test('mute / unmute state and volume controls work without AudioContext', () => {
  const audio = createSpatialAudio();
  assert.ok(audio instanceof AuraSpatialAudio);
  assert.equal(audio.supported, false);
  assert.equal(audio.muted, false);
  assert.equal(audio.eqPreset, 'bose_spatial');

  assert.equal(audio.mute(), true);
  assert.equal(audio.muted, true);
  assert.equal(audio.unmute(), false);
  assert.equal(audio.muted, false);
  assert.equal(audio.toggleMuted(), true);
  assert.equal(audio.toggleMuted(), false);
  assert.equal(audio.setMuted(true), true);
  assert.equal(audio.muted, true);
  assert.equal(audio.setMuted(false), false);

  assert.equal(audio.setVolume(0.5), 0.5);
  assert.equal(audio.setVolume(5), 2);
  assert.equal(audio.setVolume(-1), 0);

  // Mute state can be supplied at construction.
  const muted = new AuraSpatialAudio({ muted: true });
  assert.equal(muted.muted, true);
  muted.unmute();
  assert.equal(muted.muted, false);
});

test('all palette methods are safe no-ops in headless Node', async () => {
  const audio = createSpatialAudio();
  const calls = [
    () => audio.playGlassTap({ x: 1, y: 0, z: 2 }),
    () => audio.playPinchGrab(),
    () => audio.playPinchRelease({ x: -1, y: 0.2, z: 1.5 }),
    () => audio.playCurveBend(30),
    () => audio.playRadialBloom(),
    () => audio.playDimmingSweep(4),
    () => audio.playVoiceOrbPulse('listening'),
    () => audio.playModeShift('imax_cinema'),
    () => audio.setEqPreset('cinema_bass'),
  ];
  for (const call of calls) {
    assert.doesNotThrow(call);
  }
  assert.equal(audio.playGlassTap(), false);
  assert.equal(audio.playPinchGrab(), false);
  assert.equal(audio.playPinchRelease(), false);
  assert.equal(audio.playCurveBend(), false);
  assert.equal(audio.playRadialBloom(), false);
  assert.equal(audio.playDimmingSweep(5), false);
  assert.equal(audio.playVoiceOrbPulse('barge_in'), false);
  assert.equal(audio.playModeShift('hyper_gaming'), false);
  assert.equal(audio.playGlassTap({ x: 1, y: 2, z: 3 }), false, 'muted/no-op');
  assert.equal(audio.setEqPreset('gaming_footsteps'), 'gaming_footsteps');
  assert.equal(audio.setEqPreset('bogus'), 'bose_spatial');
  assert.equal(await audio.unlock(), false);
  assert.equal(audio.activeVoiceCount, 0);

  // Every named state/mode is exercised without throwing.
  for (const state of ['listening', 'thinking', 'speaking', 'barge_in', 'unknown']) {
    assert.doesNotThrow(() => audio.playVoiceOrbPulse(state));
  }
  for (const mode of ['command_center', 'imax_cinema', 'hyper_gaming', 'focus_pod', 'spatial_party']) {
    assert.doesNotThrow(() => audio.playModeShift(mode));
  }
  for (const level of [-3, 0, 1, 2, 3, 4, 5, 99, NaN]) {
    assert.doesNotThrow(() => audio.playDimmingSweep(level));
  }
  assert.doesNotThrow(() => audio.dispose());
  assert.doesNotThrow(() => audio.dispose());
  assert.equal(audio.playGlassTap(), false, 'disposed engine stays a no-op');
  assert.equal(audio.getState().disposed, true);
});

test('muted engine does not schedule any nodes even with an AudioContext', () => {
  const ctx = makeMockAudioContext();
  const audio = createSpatialAudio({ audioContext: ctx, muted: true });
  assert.equal(audio.supported, true);
  assert.equal(audio.playGlassTap(), false);
  assert.equal(audio.playModeShift('focus_pod'), false);
  assert.equal(ctx.created.oscillators.length, 0);
  assert.equal(ctx.created.noiseSources.length, 0);

  audio.unmute();
  assert.equal(audio.playGlassTap({ x: 1, y: 0, z: 2 }), true);
  assert.ok(ctx.created.oscillators.length > 0);
  assert.equal(ctx.created.panner[0].panningModel, 'HRTF');
  assert.equal(ctx.created.panner[0].distanceModel, 'inverse');
  assert.ok(ctx.created.panner[0].positionX.value > 0);
  assert.ok(ctx.created.panner[0].positionZ.value < 0);

  audio.mute();
  const before = ctx.created.oscillators.length;
  assert.equal(audio.playGlassTap(), false);
  assert.equal(ctx.created.oscillators.length, before);
});

test('EQ preset switching reconfigures the BiquadFilterNode chain', () => {
  const ctx = makeMockAudioContext();
  const audio = createSpatialAudio({ audioContext: ctx, eqPreset: 'cinema_bass' });
  assert.equal(audio.setEqPreset('voice_clarity'), 'voice_clarity');
  const filters = ctx.created.biquad;
  assert.equal(filters.length, 4);
  assert.equal(filters[0].type, 'highpass');
  assert.equal(filters[0].frequency.value, 90);
  assert.equal(filters[2].type, 'peaking');
  assert.equal(filters[2].frequency.value, 3000);
  assert.equal(filters[2].gain.value, 4);

  audio.setEqPreset('gaming_footsteps');
  const footsteps = eqFilterSpecForPreset('gaming_footsteps');
  filters.forEach((filter, i) => {
    assert.equal(filter.type, footsteps[i].type);
    assert.equal(filter.frequency.value, footsteps[i].frequency);
    assert.equal(filter.gain.value, footsteps[i].gain);
  });

  assert.equal(audio.setEqPreset('unknown'), 'bose_spatial');
  assert.equal(filters[0].type, 'lowshelf');
  assert.equal(filters[3].type, 'highshelf');
  assert.equal(audio.eqPreset, 'bose_spatial');
});

test('every synthesized sound schedules audible nodes through HRTF panners', () => {
  const ctx = makeMockAudioContext();
  const audio = createSpatialAudio({ audioContext: ctx });

  const results = [
    audio.playGlassTap({ x: -1.5, y: 0.5, z: 2 }),
    audio.playPinchGrab({ x: 1, y: 0, z: 1 }),
    audio.playPinchRelease({ x: 1, y: 0, z: 1 }),
    audio.playCurveBend(60),
    audio.playRadialBloom(),
    audio.playDimmingSweep(3),
    audio.playVoiceOrbPulse('listening'),
    audio.playVoiceOrbPulse('thinking'),
    audio.playVoiceOrbPulse('speaking'),
    audio.playVoiceOrbPulse('barge_in'),
    audio.playModeShift('command_center'),
    audio.playModeShift('imax_cinema'),
    audio.playModeShift('hyper_gaming'),
    audio.playModeShift('focus_pod'),
    audio.playModeShift('spatial_party'),
  ];
  assert.ok(results.every((r) => r === true));
  assert.ok(ctx.created.oscillators.length > 20);
  assert.ok(ctx.created.panner.length >= 10);
  assert.ok(ctx.created.panner.every((p) => p.panningModel === 'HRTF'));
  assert.ok(ctx.created.panner.every((p) => p.connections.includes(audio._master)));
  assert.ok(ctx.created.noiseSources.length > 0, 'noise whooshes are synthesized');

  // Radial bloom sits to the viewer's left; glass tap respects right placement.
  const leftPanner = ctx.created.panner.find((p) => p.positionX.value < 0);
  assert.ok(leftPanner, 'left-palm radial bloom panned left');
  // Every oscillator was started and stopped.
  for (const osc of ctx.created.oscillators) {
    assert.ok(osc.startedAt !== null && osc.stoppedAt !== null);
    assert.ok(osc.stoppedAt > osc.startedAt);
  }

  // Stereo-pan fallback path when PannerNode is unavailable.
  const ctx2 = makeMockAudioContext();
  ctx2.createPanner = undefined;
  const fallback = createSpatialAudio({ audioContext: ctx2 });
  assert.equal(fallback.playGlassTap({ x: 2, y: 0, z: 1 }), true);
  assert.ok(ctx2.created.stereo.length > 0);
  assert.ok(ctx2.created.stereo[0].pan.value > 0);

  // Disposal stops active voices and leaves state clean.
  audio.dispose();
  assert.equal(audio.activeVoiceCount, 0);
  assert.equal(audio.getState().disposed, true);
  assert.equal(audio.playGlassTap(), false);
});

test('factory and class default export behave identically', () => {
  const a = createSpatialAudio({ muted: true });
  const b = new AuraSpatialAudio({ muted: true });
  assert.deepEqual(a.getState(), b.getState());
  assert.equal(a.supported, false);
  assert.equal(a.muted, true);
  assert.equal(a.eqPreset, 'bose_spatial');
  assert.equal(a.close(), undefined);
  assert.equal(a.dispose(), undefined);
});

test('spatial cues follow successful simulator commands, focus, mute and workspace restores', async () => {
  const { SpatialWorld } = await import('../site/js/world.js');
  const { connectSpatialAudio } = await import('../site/js/spatial-audio.js');
  const world = new SpatialWorld();
  const audio = createSpatialAudio({ audioContext: makeMockAudioContext() });
  const positions = [];
  audio.playGlassTap = (position) => positions.push(position);
  const disconnect = connectSpatialAudio(world, audio);
  assert.equal(audio.volume, 0.7);
  world.execute('open_app', { target: 'YouTube' });
  const { x, y, z } = world.windows.find((win) => win.id === world.focusId);
  assert.deepEqual(positions, [{ x, y, z }]);
  world.execute('save_workspace_snapshot', { name: 'sound' });
  world.execute('audio_control', { mute: true, volumePercent: 23, eqPreset: 'cinema_bass' });
  assert.equal(audio.muted, true);
  assert.equal(audio.volume, 0.23);
  assert.equal(audio.eqPreset, 'cinema_bass');
  world.execute('open_app', { target: 'Maps' });
  assert.equal(positions.length, 1);
  world.execute('audio_control', { mute: false, spatialAnchorAudio: false });
  world.execute('focus_window', { windowId: world.focusId });
  assert.deepEqual(positions.at(-1), null);
  world.execute('load_workspace_snapshot', { name: 'sound' });
  assert.equal(audio.eqPreset, 'bose_spatial');
  assert.equal(audio.volume, 0.7);
  world.execute('focus_window', { windowId: 'missing' });
  disconnect();
  world.execute('open_app', { target: 'Maps' });
  assert.equal(positions.length, 2);
});

test('invalid audio commands leave all settings untouched', async () => {
  const { SpatialWorld } = await import('../site/js/world.js');
  const world = new SpatialWorld();
  const before = { ...world.audio };
  const result = world.execute('audio_control', { volumePercent: 18, mute: true, eqPreset: 'missing' });
  assert.equal(result.ok, false);
  assert.deepEqual(world.audio, before);
});
