// Blood Aura — Wave 15 Co-Presence Room Lab tests.
// Runs headless in Node with no browser: pure engine tests + a mock-DOM mount.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync, statSync } from 'node:fs';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

import {
  computeSpatialAudioPan,
  mergeCrdtStrokes,
  simulateHostMigration,
  mountCopresenceRoomLab,
  createInitialCopresenceState,
  snapshotCopresenceState,
  buildCopresenceRoomLabMarkup,
  ensureCopresenceLabStyles,
  COPRESENCE_DEFAULT_PIN,
  COPRESENCE_ROOM_HALF,
  DEFAULT_COPRESENCE_PEERS,
  SPATIALIZER_DEFAULTS,
  COPRESENCE_LAB_STYLE_ID,
} from '../site/js/copresence-room-lab.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = resolve(ROOT, 'site/js/copresence-room-lab.js');

const approx = (actual, expected, epsilon = 1e-3) => {
  assert.ok(
    Math.abs(actual - expected) <= epsilon,
    `expected ${actual} to be within ${epsilon} of ${expected}`,
  );
};

/* ── Mock DOM ──────────────────────────────────────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const doc = {
    activeElement: null,
    head: {
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        className: '',
        attrs: {},
        style: {},
        setAttribute(key, value) { this.attrs[key] = value; },
        getAttribute(key) { return this.attrs[key] ?? null; },
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    _headChildren: headChildren,
  };
  return doc;
}

function createMockTarget(doc, { radar = null, queryMap = {} } = {}) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector(sel) {
      if (sel === '[data-cop-radar]') return radar;
      return queryMap[sel] ?? null;
    },
    querySelectorAll() { return []; },
    getBoundingClientRect() { return { left: 0, top: 0, width: 400, height: 400 }; },
    _listeners: listeners,
    _emit(type, event) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
  };
}

function actionNode(attrs) {
  const node = {
    attrs: { ...attrs },
    getAttribute(key) { return this.attrs[key] ?? null; },
    closest(sel) {
      const match = /^\[([^\]]+)\]$/.exec(sel);
      if (match && node.attrs[match[1]] !== undefined) return node;
      return null;
    },
  };
  return node;
}

/* ── Module hygiene ────────────────────────────────────────────────────────── */

test('module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH));
  assert.ok(statSync(JS_PATH).size > 18000, 'module should be a complete implementation');
  const out = execFileSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(out.trim(), '');
  const source = readFileSync(JS_PATH, 'utf8');
  assert.ok(source.includes('export function computeSpatialAudioPan'));
  assert.ok(source.includes('export function mergeCrdtStrokes'));
  assert.ok(source.includes('export function simulateHostMigration'));
  assert.ok(source.includes('export function mountCopresenceRoomLab'));
  assert.equal(typeof computeSpatialAudioPan, 'function');
  assert.equal(typeof mergeCrdtStrokes, 'function');
  assert.equal(typeof simulateHostMigration, 'function');
  assert.equal(typeof mountCopresenceRoomLab, 'function');
  assert.equal(DEFAULT_COPRESENCE_PEERS.length, 4);
  assert.equal(COPRESENCE_DEFAULT_PIN.length, 6);
  assert.equal(COPRESENCE_ROOM_HALF, 4);
  assert.ok(SPATIALIZER_DEFAULTS.rolloffFactor > 0);
  assert.equal(COPRESENCE_LAB_STYLE_ID, 'copresence-room-lab-styles');
});

/* ── Spatializer ───────────────────────────────────────────────────────────── */

test('computeSpatialAudioPan yields equal constant-power centre at 1 m', () => {
  const centre = computeSpatialAudioPan(0, 0, 1);
  approx(centre.pan, 0);
  approx(centre.gain, 1);
  approx(centre.gainL, Math.SQRT1_2, 1e-3);
  approx(centre.gainR, Math.SQRT1_2, 1e-3);
  approx(centre.channelPower, 1, 1e-3);
  approx(centre.distance, 1);
  approx(centre.gainDb, 0);
  assert.equal(centre.gainLeft, centre.gainL);
  assert.equal(centre.gainRight, centre.gainR);
});

test('computeSpatialAudioPan is symmetric across left/right and preserves constant power', () => {
  const left = computeSpatialAudioPan(0, -2, 2);
  const right = computeSpatialAudioPan(0, 2, 2);
  assert.ok(left.gainL > left.gainR, 'left peer louder on left');
  assert.ok(right.gainR > right.gainL, 'right peer louder on right');
  approx(left.pan, -right.pan, 1e-4);
  approx(left.gainL, right.gainR, 1e-3);
  approx(left.gainR, right.gainL, 1e-3);
  approx(left.azimuthDeg, -right.azimuthDeg, 1e-3);
  approx(left.distance, right.distance, 1e-4);
  approx(left.gain, right.gain, 1e-4);
  for (const sample of [left, right, computeSpatialAudioPan(0, 0, 0.5), computeSpatialAudioPan(37, 2.2, -1.1)]) {
    approx(sample.gainL ** 2 + sample.gainR ** 2, sample.gain ** 2, 1e-3);
  }
});

test('computeSpatialAudioPan attenuates with inverse-distance rolloff and clamps far peers', () => {
  const near = computeSpatialAudioPan(0, 0, 1);
  const mid = computeSpatialAudioPan(0, 0, 2);
  const far = computeSpatialAudioPan(0, 0, 4);
  const beyond = computeSpatialAudioPan(0, 0, 500);
  assert.ok(near.gain > mid.gain && mid.gain > far.gain);
  approx(mid.gain, 1 / (1 + SPATIALIZER_DEFAULTS.rolloffFactor), 1e-3);
  approx(beyond.distance, SPATIALIZER_DEFAULTS.maxDistance, 1e-3);
  assert.ok(beyond.gain > 0);
  assert.ok(beyond.gain < far.gain, 'attenuation keeps dropping out to maxDistance');
  approx(beyond.gain, 1 / (1 + SPATIALIZER_DEFAULTS.rolloffFactor * (SPATIALIZER_DEFAULTS.maxDistance - 1)), 1e-3);
  // Closer than the reference distance never boosts above unity.
  approx(computeSpatialAudioPan(0, 0, 0.1).gain, 1, 1e-4);
  // Origin peer is centered with full gain.
  const origin = computeSpatialAudioPan(0, 0, 0);
  approx(origin.pan, 0);
  approx(origin.gain, 1);
  approx(origin.gainL, Math.SQRT1_2, 1e-3);
});

test('computeSpatialAudioPan rotates peers into listener yaw frame', () => {
  // Facing +X (yaw 90°): a peer at +X is dead centre, peer at -X still centred behind.
  const front = computeSpatialAudioPan(90, 2, 0);
  approx(front.pan, 0, 1e-3);
  approx(front.azimuthDeg, 0, 1e-2);
  // Facing +X, a peer at +Z is to the listener's left.
  const leftOfListener = computeSpatialAudioPan(90, 0, 2);
  assert.ok(leftOfListener.pan < 0);
  // Facing -Z (yaw 180°), peer at +Z is behind centre.
  const behind = computeSpatialAudioPan(180, 0, 2);
  approx(behind.pan, 0, 1e-3);
  // Rotating listener and peer by the same yaw preserves pan/distance/gain.
  const base = computeSpatialAudioPan(0, 1.5, 2.5);
  for (const yaw of [30, 90, 145, 270, -45]) {
    const rad = (yaw * Math.PI) / 180;
    const r = Math.hypot(1.5, 2.5);
    const origAngle = Math.atan2(1.5, 2.5) + rad;
    const rotated = computeSpatialAudioPan(yaw, Math.sin(origAngle) * r, Math.cos(origAngle) * r);
    approx(rotated.pan, base.pan, 1e-3);
    approx(rotated.gainL, base.gainL, 1e-3);
    approx(rotated.gainR, base.gainR, 1e-3);
  }
});

test('computeSpatialAudioPan handles invalid inputs safely', () => {
  const bad = computeSpatialAudioPan(NaN, 'nope', undefined, null);
  assert.ok(Number.isFinite(bad.pan));
  assert.ok(Number.isFinite(bad.gain));
  assert.ok(Number.isFinite(bad.gainL));
  assert.ok(Number.isFinite(bad.gainR));
  assert.ok(bad.distance >= 0);
  const left = computeSpatialAudioPan(0, -1, 0);
  assert.ok(left.pan <= -0.999);
  assert.ok(left.gainR < 0.01, 'hard-left peer silences right ear');
});

/* ── CRDT stroke merge ─────────────────────────────────────────────────────── */

const strokeA = { id: 'shared', peerId: 'alice', updatedAt: 2, color: '#f00', width: 3, points: [[0, 0], [10, 10]] };
const strokeB = { id: 'shared', peerId: 'bob', updatedAt: 5, color: '#0f0', width: 4, points: [[1, 1], [20, 20]] };
const strokeC = { id: 'other', peerId: 'carol', updatedAt: 3, color: '#00f', width: 2, points: [[5, 5]] };

test('mergeCrdtStrokes is commutative, associative and idempotent (LWW)', () => {
  const ab = mergeCrdtStrokes([strokeA], [strokeB]);
  const ba = mergeCrdtStrokes([strokeB], [strokeA]);
  assert.deepEqual(ab, ba);
  assert.equal(ab.length, 1);
  assert.equal(ab[0].peerId, 'bob', 'higher clock wins regardless of argument order');
  assert.equal(ab[0].updatedAt, 5);
  assert.equal(ab[0].color, '#0f0');

  const local = [strokeA, strokeC];
  const remote = [strokeB];
  assert.deepEqual(
    mergeCrdtStrokes(local, remote),
    mergeCrdtStrokes(remote, local),
  );
  // Idempotent.
  const once = mergeCrdtStrokes(local, remote);
  assert.deepEqual(mergeCrdtStrokes(once, once), once);
  assert.deepEqual(mergeCrdtStrokes(once, remote), once);
  assert.deepEqual(mergeCrdtStrokes([...once, ...once], []), once);
  // Associativity.
  const left = mergeCrdtStrokes(mergeCrdtStrokes([strokeA], [strokeC]), [strokeB]);
  const right = mergeCrdtStrokes([strokeA], mergeCrdtStrokes([strokeC], [strokeB]));
  assert.deepEqual(left, right);
  // Sorted deterministically by id.
  assert.deepEqual(once.map((s) => s.id), ['other', 'shared']);
});

test('mergeCrdtStrokes breaks equal-clock ties deterministically by peerId', () => {
  const x = { ...strokeA, peerId: 'zoe', updatedAt: 7, color: '#z' };
  const y = { ...strokeA, peerId: 'amy', updatedAt: 7, color: '#a' };
  const xy = mergeCrdtStrokes([x], [y]);
  const yx = mergeCrdtStrokes([y], [x]);
  assert.deepEqual(xy, yx);
  assert.equal(xy[0].peerId, 'zoe', 'lexicographically higher peerId wins tie');
  // Same peer, same clock, different payload: canonical JSON breaks tie.
  const p1 = { ...x, points: [[1, 1]] };
  const p2 = { ...x, points: [[2, 2]] };
  assert.deepEqual(mergeCrdtStrokes([p1], [p2]), mergeCrdtStrokes([p2], [p1]));
});

test('mergeCrdtStrokes clones inputs, ignores invalid entries and normalizes fields', () => {
  const input = { id: 's1', peerId: 'p1', clock: 4, points: [{ x: 1, y: 2 }, [3, 4]] };
  const merged = mergeCrdtStrokes([input], [null, { noId: true }, {}, input]);
  assert.equal(merged.length, 1);
  assert.equal(merged[0].updatedAt, 4);
  assert.deepEqual(merged[0].points, [{ x: 1, y: 2 }, { x: 3, y: 4 }]);
  merged[0].points[0].x = 999;
  merged[0].color = '#000';
  assert.equal(input.points[0].x, 1, 'input points not mutated');
  assert.equal(input.color, undefined);
  // Non-array inputs are tolerated.
  assert.deepEqual(mergeCrdtStrokes(null, undefined), []);
  assert.deepEqual(mergeCrdtStrokes('nope', {}), []);
  // Duplicate ids with same version collapse.
  assert.equal(mergeCrdtStrokes([strokeA, strokeA, strokeA], []).length, 1);
});

/* ── Host migration ────────────────────────────────────────────────────────── */

function roster() {
  return [
    { id: 'b', name: 'Bea', joinedAt: 2000, isHost: false, online: true },
    { id: 'a', name: 'Ari', joinedAt: 1000, isHost: true, online: true },
    { id: 'c', name: 'Cy', joinedAt: 3000, isHost: false, online: true },
    { id: 'd', name: 'Dee', joinedAt: 4000, isHost: false, online: false },
    { id: 'e', name: 'Eli', joinedAt: 5000, isHost: false, online: true },
  ];
}

test('simulateHostMigration keeps an online host and never mutates input', () => {
  const members = roster();
  const before = JSON.stringify(members);
  const result = simulateHostMigration(members);
  assert.equal(result.migrated, false);
  assert.equal(result.hostId, 'a');
  assert.equal(result.previousHostId, 'a');
  assert.equal(result.promotedId, null);
  assert.deepEqual(result.candidates, []);
  assert.equal(result.members.filter((m) => m.isHost).length, 1);
  assert.equal(result.members.find((m) => m.isHost).id, 'a');
  assert.equal(JSON.stringify(members), before, 'input untouched');
  // Returned members are fresh objects.
  result.members[0].name = 'changed';
  assert.equal(members[0].name, 'Bea');
});

test('simulateHostMigration promotes earliest-joined online peer deterministically', () => {
  const members = roster().map((m) => (m.id === 'a' ? { ...m, online: false } : m));
  const result = simulateHostMigration(members);
  assert.equal(result.migrated, true);
  assert.equal(result.previousHostId, 'a');
  // 'b' joined at 2000, earlier than c (3000), d (4000, offline) and e (5000).
  assert.equal(result.hostId, 'b');
  assert.equal(result.promotedId, 'b');
  assert.deepEqual(result.candidates, ['b', 'c', 'e']);
  const hosts = result.members.filter((m) => m.isHost);
  assert.equal(hosts.length, 1);
  assert.equal(hosts[0].id, 'b');
  assert.equal(result.members.find((m) => m.id === 'a').online, false);
  // Order of input array must not affect the outcome.
  const shuffled = [...members].reverse();
  assert.deepEqual(simulateHostMigration(shuffled), result);
});

test('simulateHostMigration tie-breaks equal join times by id and skips offline peers', () => {
  const members = [
    { id: 'host', joinedAt: 1, isHost: true, online: false },
    { id: 'z-early', joinedAt: 50, isHost: false, online: true },
    { id: 'a-early', joinedAt: 50, isHost: false, online: true },
    { id: 'm-offline', joinedAt: 20, isHost: false, online: false },
  ];
  const result = simulateHostMigration(members);
  assert.equal(result.migrated, true);
  assert.equal(result.hostId, 'a-early');
  assert.deepEqual(result.candidates, ['a-early', 'z-early']);
});

test('simulateHostMigration reports no candidate when every other peer is offline', () => {
  const members = [
    { id: 'host', joinedAt: 1, isHost: true, online: false },
    { id: 'p2', joinedAt: 2, isHost: false, online: false },
  ];
  const result = simulateHostMigration(members);
  assert.equal(result.migrated, false);
  assert.equal(result.hostId, null);
  assert.equal(result.previousHostId, 'host');
  assert.equal(result.promotedId, null);
  assert.equal(result.members.some((m) => m.isHost), false);
  // Repeated calls on the same input are identical.
  assert.deepEqual(simulateHostMigration(members), result);
  // Non-array / empty input is safe.
  assert.equal(simulateHostMigration(null).hostId, null);
  assert.deepEqual(simulateHostMigration([]).members, []);
});

test('simulateHostMigration elects earliest online peer when no host flag exists', () => {
  const members = [
    { id: 'b', joinedAt: 20, online: true },
    { id: 'a', joinedAt: 10, online: true },
    { id: 'c', joinedAt: 5, online: false },
  ];
  const result = simulateHostMigration(members);
  assert.equal(result.hostId, 'a');
  assert.equal(result.previousHostId, null);
  assert.equal(result.migrated, false);
  assert.equal(result.members.find((m) => m.id === 'a').isHost, true);
  assert.equal(result.members.filter((m) => m.isHost).length, 1);
});

/* ── Initial state / markup ────────────────────────────────────────────────── */

test('initial state and markup expose all four Wave 15 pillars plus PIN', () => {
  const state = createInitialCopresenceState({ listenerYawDeg: 15 });
  const snapshot = snapshotCopresenceState(state);
  assert.equal(snapshot.peers.length, 4);
  assert.equal(snapshot.pin, COPRESENCE_DEFAULT_PIN);
  assert.equal(snapshot.hostId, 'peer-nova');
  assert.ok(snapshot.selectedSpatial);
  assert.equal(snapshot.mergedStrokes.length, 3, 'conflicting stroke id merges into one');
  assert.equal(snapshot.headsetFleetCapacity, 16);
  assert.equal(snapshot.spatial.length, 4);

  const markup = buildCopresenceRoomLabMarkup(snapshot);
  assert.ok(markup.includes('Co-Presence Room Lab'));
  assert.ok(markup.includes('482 917'));
  assert.ok(markup.includes('data-cop-radar'));
  assert.ok(markup.includes('Out-of-Order Packet Replay'));
  assert.ok(markup.includes('Host Failover Demo'));
  assert.ok(markup.includes('data-cop-peer="peer-nova"'));
  assert.ok(markup.includes('stroke-shared-1'));
  assert.ok(markup.includes('Bose Open-Ear Stereo Bus'));
  assert.ok(markup.includes('16-HEADSET FLEET SYNC'));
});

/* ── Mount / controller ────────────────────────────────────────────────────── */

test('mountCopresenceRoomLab rejects invalid targets', () => {
  assert.equal(mountCopresenceRoomLab(null), null);
  assert.equal(mountCopresenceRoomLab(undefined), null);
  assert.equal(mountCopresenceRoomLab({}), null);
  assert.equal(mountCopresenceRoomLab('#missing'), null);
  const noDocTarget = { innerHTML: '' };
  assert.equal(mountCopresenceRoomLab(noDocTarget), null);
});

test('mount renders radar, spatializer, CRDT board, PIN and injects styles once', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountCopresenceRoomLab(target, { listenerYawDeg: 20 });
  assert.ok(controller);
  for (const method of [
    'movePeer', 'addStroke', 'simulatePacketReorder', 'triggerHostMigration', 'getState', 'destroy',
  ]) {
    assert.equal(typeof controller[method], 'function', `${method} should be returned`);
  }

  assert.ok(target.innerHTML.includes('data-cop-root'));
  assert.ok(target.innerHTML.includes('482 917'));
  assert.ok(target.innerHTML.includes('data-cop-peer="peer-nova"'));
  assert.ok(target.innerHTML.includes('data-cop-action="reorder"'));
  assert.ok(target.innerHTML.includes('data-cop-action="migrate"'));
  assert.ok(target.innerHTML.includes('Bose Open-Ear Stereo Bus'));

  // Stylesheet injected once, even across remounts.
  assert.equal(doc._headChildren.length, 1);
  assert.equal(doc._headChildren[0].id, COPRESENCE_LAB_STYLE_ID);
  assert.ok(doc._headChildren[0].textContent.includes('.cop-root'));
  assert.equal(ensureCopresenceLabStyles(doc, target), false);

  // Listeners are attached for interaction.
  for (const type of ['click', 'keydown', 'pointerdown', 'pointermove', 'pointerup', 'input']) {
    assert.ok(target._listeners.get(type)?.length > 0, `${type} listener attached`);
  }

  const state = controller.getState();
  assert.equal(state.peers.length, 4);
  assert.equal(state.listenerYawDeg, 20);
  assert.equal(state.pin, COPRESENCE_DEFAULT_PIN);
  assert.equal(state.hostId, 'peer-nova');
  assert.equal(state.mergedCount, 3);
  assert.equal(state.converged, true);
  assert.equal(state.replayVerified, false);
  assert.equal(state.destroyed, false);
});

test('movePeer updates spatializer state, clamps coordinates and re-renders', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountCopresenceRoomLab(target);

  const moved = controller.movePeer('peer-kite', 99, -99);
  assert.ok(moved);
  assert.equal(moved.x, COPRESENCE_ROOM_HALF);
  assert.equal(moved.z, -COPRESENCE_ROOM_HALF);
  assert.ok(moved.spatial.gainR > moved.spatial.gainL, 'front-right peer pans right');
  assert.equal(controller.movePeer('ghost', 1, 1), null);

  const state = controller.getState();
  const kite = state.peers.find((p) => p.id === 'peer-kite');
  assert.equal(kite.x, COPRESENCE_ROOM_HALF);
  assert.equal(kite.z, -COPRESENCE_ROOM_HALF);
  assert.equal(state.selectedPeerId, 'peer-kite');
  assert.ok(state.selectedSpatial.gainR > state.selectedSpatial.gainL);
  assert.ok(target.innerHTML.includes('Right '), 'pan label rendered');

  // Left-side peer flips the meters.
  controller.movePeer('peer-kite', -4, 4);
  const leftState = controller.getState();
  assert.ok(leftState.selectedSpatial.gainL > leftState.selectedSpatial.gainR);
  // Moving does not mutate the built-in default peers.
  assert.equal(DEFAULT_COPRESENCE_PEERS[1].x, 2.6);
});

test('addStroke merges LWW strokes and resets replay verification', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountCopresenceRoomLab(target);
  const initial = controller.getState();
  assert.equal(initial.mergedCount, 3);

  const reordered = controller.simulatePacketReorder();
  assert.equal(reordered.converged, true);
  assert.equal(controller.getState().replayVerified, true);

  const added = controller.addStroke('local');
  assert.equal(added.ok, true);
  assert.equal(added.side, 'local');
  assert.equal(added.merged.length, 4);
  assert.equal(controller.getState().replayVerified, false);
  assert.equal(controller.getState().localStrokes.length, 3);

  // Remote wins on higher clock for same id, commutatively.
  controller.addStroke('remote', { id: 'contested', peerId: 'r1', updatedAt: 99, color: '#fff', points: [[1, 1]] });
  controller.addStroke('local', { id: 'contested', peerId: 'l1', updatedAt: 12, color: '#000', points: [[2, 2]] });
  const contested = controller.getState().mergedStrokes.find((s) => s.id === 'contested');
  assert.equal(contested.peerId, 'r1');
  assert.equal(contested.color, '#fff');

  const remoteAdded = controller.addStroke('remote');
  assert.equal(remoteAdded.ok, true);
  assert.equal(remoteAdded.merged.length, 6);
  assert.equal(controller.addStroke('bogus').ok, false);
});

test('addStroke rejects invalid sides and strokes', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountCopresenceRoomLab(target);
  assert.equal(controller.addStroke('sideways').ok, false);
  const before = controller.getState().localStrokes.length;
  // Object overload adds locally.
  const viaObject = controller.addStroke({ id: 'local-custom', points: [[10, 10], [20, 20]] });
  assert.equal(viaObject.ok, true);
  assert.equal(viaObject.side, 'local');
  assert.equal(controller.getState().localStrokes.length, before + 1);
});

test('simulatePacketReorder proves convergence deterministically across permutations', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountCopresenceRoomLab(target);

  controller.addStroke('remote', { id: 'remote-extra', peerId: 'rk', updatedAt: 8, points: [[250, 80], [300, 60]] });
  const first = controller.simulatePacketReorder();
  assert.equal(first.converged, true);
  assert.equal(first.ok, true);
  assert.deepEqual(first.order, ['stroke-shared-1', 'stroke-remote-3', 'remote-extra']);
  assert.equal(first.reorderCount, 1);
  const mergedJson = JSON.stringify(first.merged);
  assert.equal(first.merged.length, 4);
  assert.equal(controller.getState().replayVerified, true);
  assert.equal(controller.getState().converged, true);
  assert.equal(first.deliveries, 5, '3 remote + 2 local deliveries');

  // Second replay rotates the delivery order but converges to the same document.
  const second = controller.simulatePacketReorder();
  assert.equal(second.converged, true);
  assert.equal(second.reorderCount, 2);
  assert.equal(JSON.stringify(second.merged), mergedJson);
  assert.notDeepEqual(second.order, first.order);

  // Canonical merge equals the replay result.
  const state = controller.getState();
  assert.deepEqual(mergeCrdtStrokes(state.localStrokes, state.remoteStrokes), state.mergedStrokes);
});

test('triggerHostMigration fails over through online peers then reports exhaustion', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountCopresenceRoomLab(target);

  const first = controller.triggerHostMigration();
  assert.equal(first.ok, true);
  assert.equal(first.migrated, true);
  assert.equal(first.previousHostId, 'peer-nova');
  assert.equal(first.promotedId, 'peer-kite');
  assert.equal(first.hostId, 'peer-kite');
  assert.equal(controller.getState().hostId, 'peer-kite');
  assert.equal(controller.getState().previousHostId, 'peer-nova');
  assert.equal(controller.getState().migrationCount, 1);
  assert.equal(controller.getState().peers.find((p) => p.id === 'peer-nova').online, false);
  assert.ok(target.innerHTML.includes('peer-kite'));

  // Selected peer changed from offline previous host when needed.
  if (controller.getState().selectedPeerId === 'peer-nova') {
    assert.equal(controller.getState().selectedPeerId, 'peer-kite');
  }

  const second = controller.triggerHostMigration();
  assert.equal(second.hostId, 'peer-mira');
  const third = controller.triggerHostMigration();
  assert.equal(third.hostId, 'peer-orin');
  assert.equal(controller.getState().migrationCount, 3);

  // All peers offline: no candidate, no crash.
  const fourth = controller.triggerHostMigration();
  assert.equal(fourth.ok, false);
  assert.equal(fourth.reason, 'no-online-peers');
  assert.equal(fourth.migrated, false);
  assert.equal(controller.getState().hostId, null);
  const fifth = controller.triggerHostMigration();
  assert.equal(fifth.ok, false);
});

test('click, input and pointer events are wired through delegation', () => {
  const doc = createMockDocument();
  const radar = {
    getBoundingClientRect() { return { left: 0, top: 0, width: 400, height: 400 }; },
  };
  const target = createMockTarget(doc, { radar });
  const controller = mountCopresenceRoomLab(target);

  // Reorder button.
  target._emit('click', { target: actionNode({ 'data-cop-action': 'reorder' }) });
  assert.equal(controller.getState().replayVerified, true);
  assert.equal(controller.getState().reorderCount, 1);

  // Migrate button.
  target._emit('click', { target: actionNode({ 'data-cop-action': 'migrate' }) });
  assert.equal(controller.getState().hostId, 'peer-kite');

  // Add stroke buttons.
  const before = controller.getState().mergedCount;
  target._emit('click', { target: actionNode({ 'data-cop-action': 'add-local' }) });
  target._emit('click', { target: actionNode({ 'data-cop-action': 'add-remote' }) });
  assert.equal(controller.getState().mergedCount, before + 2);

  // Peer selection via chip and radar node.
  target._emit('click', { target: actionNode({ 'data-cop-select': 'peer-mira' }) });
  assert.equal(controller.getState().selectedPeerId, 'peer-mira');
  target._emit('click', { target: actionNode({ 'data-cop-peer': 'peer-orin' }) });
  assert.equal(controller.getState().selectedPeerId, 'peer-orin');

  // Yaw slider event.
  target._emit('input', { target: { ...actionNode({ 'data-cop-yaw': '' }), value: '90' } });
  assert.equal(controller.getState().listenerYawDeg, 90);

  // Pointer drag moves a peer: top-right quadrant -> x>0, z>0.
  target._emit('pointerdown', {
    target: actionNode({ 'data-cop-peer': 'peer-kite' }),
    pointerId: 1,
    preventDefault() {},
    clientX: 300,
    clientY: 100,
  });
  target._emit('pointermove', { clientX: 300, clientY: 100 });
  const moved = controller.getState().peers.find((p) => p.id === 'peer-kite');
  assert.ok(moved.x > 0);
  assert.ok(moved.z > 0);
  target._emit('pointerup', {});
  const afterUp = { ...moved };
  target._emit('pointermove', { clientX: 60, clientY: 340 });
  const notMoved = controller.getState().peers.find((p) => p.id === 'peer-kite');
  assert.deepEqual(notMoved, afterUp, 'drag ends on pointerup');

  // Keyboard selection on radar peer.
  target._emit('keydown', {
    key: 'Enter',
    target: actionNode({ 'data-cop-peer': 'peer-mira' }),
    preventDefault() {},
  });
  assert.equal(controller.getState().selectedPeerId, 'peer-mira');
});

test('mounting twice tears down previous instance; destroy clears markup and listeners', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const first = mountCopresenceRoomLab(target);
  const second = mountCopresenceRoomLab(target);
  assert.equal(first.destroyed, true);
  assert.equal(second.destroyed, false);
  assert.equal(first.destroy(), false, 'already destroyed');
  assert.equal(doc._headChildren.length, 1, 'style not duplicated');

  assert.equal(second.destroy(), true);
  assert.equal(second.destroy(), false);
  assert.equal(target.innerHTML, '');
  assert.equal(second.getState().destroyed, true);
  assert.equal(second.getState().peers.length, 4);
  for (const list of target._listeners.values()) {
    assert.equal(list.length, 0, 'all listeners removed on destroy');
  }

  // Actions after destroy are safe and inert.
  assert.equal(second.movePeer('peer-kite', 1, 1), null);
  assert.equal(second.addStroke('local').ok, false);
  assert.equal(second.simulatePacketReorder().ok, false);
  assert.equal(second.triggerHostMigration().ok, false);

  // Remount after destroy works cleanly.
  const third = mountCopresenceRoomLab(target, { pin: '123456', listenerYawDeg: -30 });
  assert.ok(target.innerHTML.includes('123 456'));
  assert.equal(third.getState().listenerYawDeg, -30);
  third.destroy();
});

test('custom options feed peers, PIN, strokes and initial selection', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountCopresenceRoomLab(target, {
    pin: '11-2233', // invalid format falls back to default
    selectedPeerId: 'peer-orin',
    peers: [
      { id: 'p1', name: 'One', x: 1, z: 1, joinedAt: 10, isHost: true },
      { id: 'p2', name: 'Two', x: -1, z: 1, joinedAt: 20 },
    ],
    localStrokes: [{ id: 'l1', peerId: 'me', updatedAt: 1, points: [[10, 10]] }],
    remoteStrokes: [{ id: 'r1', peerId: 'them', updatedAt: 2, points: [[20, 20]] }],
  });
  const state = controller.getState();
  assert.equal(state.pin, COPRESENCE_DEFAULT_PIN);
  assert.equal(state.peers.length, 2);
  assert.equal(state.hostId, 'p1');
  // Unknown selectedPeerId falls back to an online non-host peer.
  assert.equal(state.selectedPeerId, 'p2');
  assert.equal(state.mergedCount, 2);
  controller.destroy();
});
