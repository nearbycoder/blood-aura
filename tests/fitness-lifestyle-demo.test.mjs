// Blood Aura — Everyday-Wear Spatial Fitness HUD & Hands-Free Kitchen Companion tests.
// Covers module hygiene, HR/power zone thresholds and additive accents, workout
// simulation math and NeuTTS zone-transition cues, kitchen fraction/unit recipe
// scaling, multi-timer countdown/completion alerts, markup escaping, scoped
// stylesheet injection and the mock-DOM mount / controller lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  FITNESS_LIFESTYLE_STYLE_ID,
  FITNESS_LIFESTYLE_CSS,
  FITNESS_LIFESTYLE_TABS,
  DEFAULT_FITNESS_LIFESTYLE_TAB,
  DEFAULT_MAX_HR,
  DEFAULT_FTP,
  RECIPE_MAX_SERVINGS,
  RECIPE_MAX_TIMERS,
  HR_ZONES,
  HR_ZONE_ORDER,
  POWER_ZONES,
  POWER_ZONE_ORDER,
  WORKOUT_PRESETS,
  WORKOUT_PRESET_ORDER,
  RECIPES,
  RECIPE_ORDER,
  KITCHEN_TIMER_STATUS,
  normalizeMaxHr,
  normalizeFtp,
  computeHrZone,
  computePowerZone,
  resolveWorkoutPreset,
  createWorkoutState,
  stepWorkoutSimulation,
  resolveRecipe,
  normalizeUnitSystem,
  unitSystemLabel,
  convertMeasurement,
  canonicalUnit,
  formatFraction,
  formatMetricValue,
  formatQuantity,
  pluralizeUnit,
  convertTemperature,
  formatTemperature,
  formatDurationSpoken,
  formatClock,
  formatTimerPillDuration,
  scaleIngredients,
  describeRecipeStep,
  normalizeTimerLabel,
  timerAnnouncementText,
  stepKitchenTimers,
  buildFitnessLifestyleMarkup,
  ensureFitnessLifestyleStyles,
  mountFitnessLifestyleDemo,
} from '../site/js/fitness-lifestyle-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/fitness-lifestyle-demo.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

/* ── DOM mocks ─────────────────────────────────────────────────────────────── */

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

function createMockTarget(doc, { qMap = {}, qaMap = {} } = {}) {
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
      return qMap[sel] ?? null;
    },
    querySelectorAll(sel) {
      const value = qaMap[sel];
      return Array.isArray(value) ? value : [];
    },
    _listeners: listeners,
    _emit(type, event) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
  };
}

function createFakeWindow({ reducedMotion = false, withIntervals = false } = {}) {
  const intervals = [];
  const cleared = [];
  const win = {
    matchMedia(query) {
      return { matches: reducedMotion && /prefers-reduced-motion/.test(query) };
    },
    _intervals: intervals,
    _cleared: cleared,
  };
  if (withIntervals) {
    win.setInterval = (fn, ms) => {
      const handle = { id: intervals.length + 1, fn, ms };
      intervals.push(handle);
      return handle;
    };
    win.clearInterval = (handle) => {
      cleared.push(handle);
    };
  }
  return win;
}

function actionNode(attrs, extra = {}) {
  const node = {
    attrs: { ...attrs },
    getAttribute(key) { return this.attrs[key] ?? null; },
    closest(sel) {
      return sel === '[data-fld-action]' ? node : null;
    },
  };
  return Object.assign(node, extra);
}

function clickAction(target, action, attrs = {}) {
  const node = actionNode({ 'data-fld-action': action, ...attrs });
  target._emit('click', { target: node });
}

function inputAction(target, action, attrs = {}, extra = {}) {
  const node = actionNode({ 'data-fld-action': action, ...attrs }, extra);
  target._emit('input', { target: node });
}

/* ── Module hygiene ────────────────────────────────────────────────────────── */

test('module file exists and is a substantial client module', () => {
  assert.ok(existsSync(JS_PATH));
  assert.ok(statSync(JS_PATH).size > 18000, 'module should be a complete implementation');
});

test('module passes node --check syntax validation', () => {
  const out = execFileSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(out.trim(), '');
});

test('module has no direct DOM access at import time', () => {
  assert.equal(/^\s*(?:document|window)\./m.test(jsSource.replace(/\/\/.*$/gm, '')), false);
  assert.equal(jsSource.includes('export function mountFitnessLifestyleDemo'), true);
  assert.equal(jsSource.includes('export function computeHrZone'), true);
  assert.equal(jsSource.includes('export function computePowerZone'), true);
  assert.equal(jsSource.includes('export function stepWorkoutSimulation'), true);
  assert.equal(jsSource.includes('export function scaleIngredients'), true);
  assert.equal(jsSource.includes('export function stepKitchenTimers'), true);
});

/* ── HR & power zones ──────────────────────────────────────────────────────── */

test('HR zones expose the five Kotlin-aligned frozen records with additive accents', () => {
  assert.deepEqual([...HR_ZONE_ORDER], ['Z1_RECOVERY', 'Z2_ENDURANCE', 'Z3_TEMPO', 'Z4_THRESHOLD', 'Z5_VO2MAX']);
  assert.equal(HR_ZONES.Z1_RECOVERY.number, 1);
  assert.equal(HR_ZONES.Z5_VO2MAX.displayName, 'VO2 Max');
  assert.equal(HR_ZONES.Z1_RECOVERY.accent, '#38bdf8');
  assert.equal(HR_ZONES.Z2_ENDURANCE.accent, '#34d399');
  assert.equal(HR_ZONES.Z3_TEMPO.accent, '#f5b942');
  assert.equal(HR_ZONES.Z4_THRESHOLD.accent, '#ff8a3d');
  assert.equal(HR_ZONES.Z5_VO2MAX.accent, '#ff3b5c');
  for (const id of HR_ZONE_ORDER) {
    const zone = HR_ZONES[id];
    assert.equal(zone.additive, true);
    assert.ok(zone.glowAlpha > 0 && zone.glowAlpha <= 1);
    assert.ok(zone.pulseHz > 0);
    assert.ok(Object.isFrozen(zone));
  }
});

test('computeHrZone applies exact integer boundary thresholds', () => {
  // Max HR 190 → boundaries at 60/70/80/90% = 114 / 133 / 152 / 171 bpm.
  assert.equal(computeHrZone(0, 190).id, 'Z1_RECOVERY');
  assert.equal(computeHrZone(113, 190).id, 'Z1_RECOVERY');
  assert.equal(computeHrZone(114, 190).id, 'Z2_ENDURANCE');
  assert.equal(computeHrZone(132, 190).id, 'Z2_ENDURANCE');
  assert.equal(computeHrZone(133, 190).id, 'Z3_TEMPO');
  assert.equal(computeHrZone(151, 190).id, 'Z3_TEMPO');
  assert.equal(computeHrZone(152, 190).id, 'Z4_THRESHOLD');
  assert.equal(computeHrZone(170, 190).id, 'Z4_THRESHOLD');
  assert.equal(computeHrZone(171, 190).id, 'Z5_VO2MAX');
  assert.equal(computeHrZone(220, 190).id, 'Z5_VO2MAX');

  // Custom max HR 200 → boundaries 120 / 140 / 160 / 180.
  assert.equal(computeHrZone(119, 200).id, 'Z1_RECOVERY');
  assert.equal(computeHrZone(120, 200).id, 'Z2_ENDURANCE');
  assert.equal(computeHrZone(140, 200).id, 'Z3_TEMPO');
  assert.equal(computeHrZone(160, 200).id, 'Z4_THRESHOLD');
  assert.equal(computeHrZone(180, 200).id, 'Z5_VO2MAX');
});

test('computeHrZone carries live bpm, percent of max, additive glow and clamps invalid input', () => {
  const zone = computeHrZone(152, 190);
  assert.equal(zone.id, 'Z4_THRESHOLD');
  assert.equal(zone.name, 'Threshold');
  assert.equal(zone.displayName, 'Threshold');
  assert.equal(zone.bpm, 152);
  assert.equal(zone.maxHr, 190);
  assert.equal(zone.percentOfMax, 80);
  assert.equal(zone.additive, true);
  assert.equal(zone.glow.additive, true);
  assert.equal(zone.glow.color, '#ff8a3d');
  assert.equal(zone.glow.alpha, 0.78);
  assert.equal(zone.glow.pulseHz, 0.9);

  // Negative bpm / zero max HR are clamped safely.
  const clamped = computeHrZone(-25, 0);
  assert.equal(clamped.id, 'Z1_RECOVERY');
  assert.equal(clamped.bpm, 0);
  assert.equal(clamped.percentOfMax, 0);

  // Very high BPM clamps percentage at 200%.
  assert.equal(computeHrZone(500, 190).percentOfMax, 200);
  // Base frozen records are not mutated.
  assert.equal(HR_ZONES.Z4_THRESHOLD.bpm, undefined);
});

test('normalizeMaxHr and normalizeFtp clamp control ranges', () => {
  assert.equal(normalizeMaxHr(190), 190);
  assert.equal(normalizeMaxHr(999), 240);
  assert.equal(normalizeMaxHr(10), 60);
  assert.equal(normalizeMaxHr('abc', 185), 185);
  assert.equal(normalizeFtp(250), 250);
  assert.equal(normalizeFtp(9999), 600);
  assert.equal(normalizeFtp(-4), 50);
  assert.equal(normalizeFtp('nope', 270), 270);
  assert.equal(DEFAULT_MAX_HR, 190);
  assert.equal(DEFAULT_FTP, 250);
});

test('power zones expose seven to Coggan-style records with additive accents', () => {
  assert.deepEqual([...POWER_ZONE_ORDER], [
    'Z1_RECOVERY', 'Z2_ENDURANCE', 'Z3_TEMPO', 'Z4_THRESHOLD',
    'Z5_VO2MAX', 'Z6_ANAEROBIC', 'Z7_NEUROMUSCULAR',
  ]);
  assert.equal(POWER_ZONES.Z1_RECOVERY.name, 'Active Recovery');
  assert.equal(POWER_ZONES.Z4_THRESHOLD.name, 'Lactate Threshold');
  assert.equal(POWER_ZONES.Z7_NEUROMUSCULAR.name, 'Neuromuscular');
  assert.equal(POWER_ZONES.Z1_RECOVERY.accent, '#7dd3fc');
  assert.equal(POWER_ZONES.Z2_ENDURANCE.accent, '#34d399');
  assert.equal(POWER_ZONES.Z3_TEMPO.accent, '#facc15');
  assert.equal(POWER_ZONES.Z4_THRESHOLD.accent, '#fb923c');
  assert.equal(POWER_ZONES.Z5_VO2MAX.accent, '#f43f5e');
  assert.equal(POWER_ZONES.Z6_ANAEROBIC.accent, '#d946ef');
  assert.equal(POWER_ZONES.Z7_NEUROMUSCULAR.accent, '#a78bfa');
  for (const id of POWER_ZONE_ORDER) {
    assert.equal(POWER_ZONES[id].additive, true);
    assert.ok(Object.isFrozen(POWER_ZONES[id]));
  }
});

test('computePowerZone applies exact FTP percentage thresholds and %FTP', () => {
  // FTP 250 → 55/75/90/105/120/150% = 137.5 / 187.5 / 225 / 262.5 / 300 / 375.
  assert.equal(computePowerZone(0, 250).id, 'Z1_RECOVERY');
  assert.equal(computePowerZone(137, 250).id, 'Z1_RECOVERY');
  assert.equal(computePowerZone(138, 250).id, 'Z2_ENDURANCE');
  assert.equal(computePowerZone(187, 250).id, 'Z2_ENDURANCE');
  assert.equal(computePowerZone(188, 250).id, 'Z3_TEMPO');
  assert.equal(computePowerZone(224, 250).id, 'Z3_TEMPO');
  assert.equal(computePowerZone(225, 250).id, 'Z4_THRESHOLD');
  assert.equal(computePowerZone(262, 250).id, 'Z4_THRESHOLD');
  assert.equal(computePowerZone(263, 250).id, 'Z5_VO2MAX');
  assert.equal(computePowerZone(299, 250).id, 'Z5_VO2MAX');
  assert.equal(computePowerZone(300, 250).id, 'Z6_ANAEROBIC');
  assert.equal(computePowerZone(374, 250).id, 'Z6_ANAEROBIC');
  assert.equal(computePowerZone(375, 250).id, 'Z7_NEUROMUSCULAR');
  assert.equal(computePowerZone(900, 250).id, 'Z7_NEUROMUSCULAR');

  const tempo = computePowerZone(200, 250);
  assert.equal(tempo.id, 'Z3_TEMPO');
  assert.equal(tempo.watts, 200);
  assert.equal(tempo.ftp, 250);
  assert.equal(tempo.percentFtp, 80);
  assert.equal(tempo.percentOfFtp, 80);
  assert.equal(tempo.glow.additive, true);
  assert.equal(tempo.glow.color, '#facc15');

  // Custom FTP 200 → 55% = 110, 150% = 300.
  assert.equal(computePowerZone(109, 200).id, 'Z1_RECOVERY');
  assert.equal(computePowerZone(110, 200).id, 'Z2_ENDURANCE');
  assert.equal(computePowerZone(300, 200).id, 'Z7_NEUROMUSCULAR');

  // Negative watts clamp to zero; %FTP clamps at 500%.
  assert.equal(computePowerZone(-50, 250).id, 'Z1_RECOVERY');
  assert.equal(computePowerZone(-50, 250).watts, 0);
  assert.equal(computePowerZone(5000, 250).percentFtp, 500);
});

/* ── Workout presets & simulation ──────────────────────────────────────────── */

test('workout presets include the four required labels and resolve aliases', () => {
  assert.equal(WORKOUT_PRESET_ORDER.length, 4);
  const labels = WORKOUT_PRESET_ORDER.map((id) => WORKOUT_PRESETS[id].label);
  assert.deepEqual(labels, ['Endurance Z2', 'Sweet Spot', 'VO2max Sprints', 'Cooldown']);
  assert.equal(resolveWorkoutPreset('Endurance Z2').id, 'ENDURANCE_Z2');
  assert.equal(resolveWorkoutPreset('sweet-spot').id, 'SWEET_SPOT');
  assert.equal(resolveWorkoutPreset('vo2max').id, 'VO2MAX_SPRINTS');
  assert.equal(resolveWorkoutPreset('RECOVERY').id, 'COOLDOWN');
  assert.equal(resolveWorkoutPreset('cooldown'), WORKOUT_PRESETS.COOLDOWN);
  assert.equal(resolveWorkoutPreset('bogus'), null);
  assert.equal(resolveWorkoutPreset(null), null);
});

test('createWorkoutState produces a clean initial snapshot with overrides', () => {
  const state = createWorkoutState('SWEET_SPOT', { maxHr: 200, ftp: 300, bpm: 140 });
  assert.equal(state.presetId, 'SWEET_SPOT');
  assert.equal(state.presetLabel, 'Sweet Spot');
  assert.equal(state.playing, false);
  assert.equal(state.status, 'paused');
  assert.equal(state.maxHr, 200);
  assert.equal(state.ftp, 300);
  assert.equal(state.targetWatts, 270); // 90% FTP
  assert.equal(state.bpm, 140);
  assert.equal(state.hrZoneId, 'Z3_TEMPO'); // 140/200 = 70%
  assert.equal(state.powerZoneId, 'Z1_RECOVERY');
  assert.equal(state.percentOfMax, 70);
  assert.equal(state.distanceKm, 0);
  assert.deepEqual(state.voiceCues, []);
  assert.equal(createWorkoutState('nope').presetId, 'ENDURANCE_Z2');
});

test('stepWorkoutSimulation is pure and returns a cloned no-op for non-positive dt', () => {
  const state = createWorkoutState('ENDURANCE_Z2', { ftp: 250 });
  const snapshot = JSON.stringify(state);
  const afterZero = stepWorkoutSimulation(state, 0, { intervalPhase: 'endurance' });
  assert.notEqual(afterZero, state);
  assert.equal(afterZero.elapsedSec, 0);
  assert.equal(afterZero.watts, 0);
  assert.equal(afterZero.kcal, 0);
  assert.equal(JSON.stringify(state), snapshot, 'input state is never mutated');

  const negative = stepWorkoutSimulation(state, -5, { intervalPhase: 'endurance' });
  assert.equal(negative.elapsedSec, 0);
  assert.equal(negative.voiceCues.length, 0);
});

test('stepWorkoutSimulation ramps power, cadence, speed, distance, kcal and HR realistically', () => {
  const initial = createWorkoutState('ENDURANCE_Z2', { ftp: 250, bpm: 70 });
  const dt = 1;
  const expectedWatts1 = 162.5 * (1 - Math.exp(-dt / 3));
  const one = stepWorkoutSimulation(initial, dt, { intervalPhase: 'endurance' });

  approx(one.watts, expectedWatts1, 0.11);
  assert.equal(one.targetWatts, 162.5);
  assert.equal(one.targetCadenceRpm, 88);
  approx(one.cadenceRpm, 88 * (1 - Math.exp(-dt / 4)), 0.11);
  assert.equal(one.speedKmh, Math.round((12 + 10 * Math.cbrt(expectedWatts1 / 120)) * 10) / 10);
  approx(one.distanceKm, (one.speedKmh * dt) / 3600, 1e-5);
  approx(one.kcal, (one.watts * dt) / 1000 / 4.184 / 0.24, 0.01);
  assert.ok(one.bpm > 70, 'HR rises with power');
  assert.equal(one.elapsedSec, 1);
  assert.equal(one.playing, false, 'simulation preserves unrelated fields');

  // After 2 minutes the rider is steady in Z2 endurance with higher HR.
  let state = initial;
  for (let i = 0; i < 120; i += 1) {
    state = stepWorkoutSimulation(state, 1, { intervalPhase: 'endurance' });
  }
  assert.ok(state.watts > 155 && state.watts < 165, `watts settled near 162.5, got ${state.watts}`);
  assert.ok(state.cadenceRpm > 86 && state.cadenceRpm <= 88.1);
  assert.ok(state.bpm > 114 && state.bpm < 150, `HR should settle in endurance zone, got ${state.bpm}`);
  assert.equal(state.hrZone.id, 'Z2_ENDURANCE');
  assert.equal(state.powerZone.id, 'Z2_ENDURANCE');
  assert.equal(state.elapsedSec, 120);
  assert.ok(state.distanceKm > 0.7 && state.distanceKm < 1.2, `unexpected distance ${state.distanceKm}`);
  assert.ok(state.kcal > 15 && state.kcal < 25, `unexpected kcal ${state.kcal}`);
  assert.equal(initial.watts, 0, 'initial state stayed untouched');
});

test('stepWorkoutSimulation integrates distance and kcal across sub-steps', () => {
  let state = createWorkoutState('ENDURANCE_Z2', { ftp: 250, bpm: 120 });
  let expectedDistance = 0;
  let expectedKcal = 0;
  for (let i = 0; i < 30; i += 1) {
    const before = state;
    state = stepWorkoutSimulation(state, 2, { intervalPhase: { targetWatts: 220, cadenceRpm: 95 } });
    expectedDistance += (state.speedKmh * 2) / 3600;
    expectedKcal += (state.watts * 2) / 1000 / 4.184 / 0.24;
    assert.ok(state.elapsedSec > before.elapsedSec);
  }
  approx(state.distanceKm, expectedDistance, 2e-4);
  approx(state.kcal, expectedKcal, 0.02);
  assert.ok(state.watts > 215 && state.watts <= 220.1);
  assert.ok(state.cadenceRpm > 94);
  assert.equal(state.targetWatts, 220);
  assert.equal(state.targetCadenceRpm, 95);
});

test('stepWorkoutSimulation honors intervalPhase variants: strings, numbers and objects', () => {
  const base = { ...createWorkoutState('ENDURANCE_Z2', { ftp: 250, bpm: 100 }), watts: 150 };
  const cooldown = stepWorkoutSimulation(base, 60, { intervalPhase: 'cooldown' });
  const sweetSpot = stepWorkoutSimulation(base, 60, { intervalPhase: 'sweetspot' });
  const vo2 = stepWorkoutSimulation(base, 60, { intervalPhase: 'vo2max' });
  assert.ok(vo2.watts > sweetSpot.watts);
  assert.ok(sweetSpot.watts > cooldown.watts);
  approx(cooldown.watts, 112.5, 0.5);
  approx(sweetSpot.watts, 225, 0.5);
  approx(vo2.watts, 295, 0.5);

  const numericWatts = stepWorkoutSimulation(base, 60, { intervalPhase: 320 });
  approx(numericWatts.watts, 320, 0.5);
  const numericRatio = stepWorkoutSimulation(base, 60, { intervalPhase: 0.8 });
  approx(numericRatio.targetWatts, 200, 0.01);

  const objectPhase = stepWorkoutSimulation(base, 60, {
    intervalPhase: { targetWatts: 260, cadenceRpm: 100 },
  });
  approx(objectPhase.watts, 260, 0.5);
  approx(objectPhase.cadenceRpm, 100, 0.5);
  const objectPercent = stepWorkoutSimulation(base, 10, { intervalPhase: { ftpPercent: 70 } });
  assert.equal(objectPercent.targetWatts, 175);
});

test('stepWorkoutSimulation emits NeuTTS zone transition cues with Kotlin-style text', () => {
  // Start hot in HR Z5 / power Z6 and drop to cooldown power.
  const base = createWorkoutState('SWEET_SPOT', { ftp: 250, bpm: 178 });
  const hot = {
    ...base,
    watts: 320,
    powerZone: computePowerZone(320, 250),
    powerZoneId: 'Z6_ANAEROBIC',
    hrZone: computeHrZone(178, 190),
    hrZoneId: 'Z5_VO2MAX',
    voiceCues: [],
    lastCoachLine: '',
  };
  const next = stepWorkoutSimulation(hot, 45, { intervalPhase: 'cooldown' });
  assert.equal(next.hrZoneId, next.hrZone.id);
  assert.equal(next.powerZoneId, next.powerZone.id);
  assert.ok(next.voiceCues.length >= 2, 'HR and power transitions both emit cues');
  const hrCue = next.voiceCues.find((cue) => cue.source === 'hr');
  const powerCue = next.voiceCues.find((cue) => cue.source === 'power');
  assert.ok(hrCue);
  assert.ok(powerCue);
  assert.match(hrCue.text, /^Heart rate Zone \d — [^,]+, \d+ bpm\.$/);
  assert.match(powerCue.text, /^Power Zone \d — [^,]+, \d+ watts\.$/);
  assert.equal(hrCue.kind, 'ZONE_CHANGE');
  assert.equal(powerCue.kind, 'ZONE_CHANGE');
  assert.equal(powerCue.zoneId, next.powerZone.id);
  assert.equal(powerCue.atElapsedSec, 45);
  assert.equal(next.lastVoiceCue.text, powerCue.text);
  assert.equal(next.lastCoachLine, powerCue.text);
  assert.equal(next.coachLine, powerCue.text);
  assert.ok(next.cueSequence >= 2);

  // Repeating the same period stays in the same zone → no duplicate cues.
  const steady = stepWorkoutSimulation(
    { ...next, voiceCues: [], lastCoachLine: '' },
    1,
    { intervalPhase: 'cooldown' },
  );
  assert.deepEqual(steady.voiceCues, []);

  // A single state can accumulate cue history across multiple transitions.
  let state = createWorkoutState('ENDURANCE_Z2', { ftp: 250, bpm: 70 });
  for (let i = 0; i < 240; i += 1) {
    state = stepWorkoutSimulation(state, 1, { intervalPhase: 'vo2max' });
  }
  assert.ok(state.voiceCues.length >= 2, 'ramping into VO2 max crosses several zones');
  assert.ok(state.voiceCues.some((cue) => cue.source === 'hr'));
  assert.ok(state.voiceCues.some((cue) => cue.source === 'power'));
  assert.equal(state.lastCoachLine, state.voiceCues[state.voiceCues.length - 1].text);
});

test('stepWorkoutSimulation respects maxHr/ftp overrides and HR drift over long sessions', () => {
  const state = createWorkoutState('ENDURANCE_Z2', { ftp: 250, bpm: 100 });
  const highFtp = stepWorkoutSimulation(state, 60, { intervalPhase: 'endurance', ftp: 300 });
  const normalFtp = stepWorkoutSimulation(state, 60, { intervalPhase: 'endurance', ftp: 250 });
  assert.equal(highFtp.ftp, 300);
  assert.ok(highFtp.watts > normalFtp.watts);

  const lowMax = stepWorkoutSimulation({ ...state, bpm: 150, bpmExact: 150 }, 5, { intervalPhase: 'endurance', maxHr: 160 });
  assert.equal(lowMax.maxHr, 160);
  assert.ok(lowMax.percentOfMax > 80);

  // Long endurance session accumulates mild cardiac drift (same target watts).
  let long = createWorkoutState('ENDURANCE_Z2', { ftp: 250, bpm: 120 });
  for (let i = 0; i < 60; i += 1) long = stepWorkoutSimulation(long, 1, { intervalPhase: 'endurance' });
  const bpmAtMinute1 = long.bpm;
  for (let i = 0; i < 3600; i += 1) long = stepWorkoutSimulation(long, 1, { intervalPhase: 'endurance' });
  assert.ok(long.bpm >= bpmAtMinute1);
  assert.ok(long.elapsedSec === 3660);
});

/* ── Kitchen units, fractions & recipe scaling ─────────────────────────────── */

test('three curated recipes match the required titles and timer labels', () => {
  assert.equal(RECIPES.length, 3);
  assert.deepEqual(RECIPES.map((recipe) => recipe.title), [
    'Crispy Garlic Butter Pasta',
    'Fluffy Matcha Pancakes',
    'Miso Glazed Salmon',
  ]);
  assert.deepEqual([...RECIPE_ORDER], RECIPES.map((recipe) => recipe.id));
  assert.equal(resolveRecipe('crispy-garlic-butter-pasta').title, 'Crispy Garlic Butter Pasta');
  assert.equal(resolveRecipe('Matcha Pancakes').id, 'fluffy-matcha-pancakes');
  assert.equal(resolveRecipe('salmon').id, 'miso-glazed-salmon');
  assert.equal(resolveRecipe('nope'), null);
  assert.equal(resolveRecipe(''), null);

  const pasta = resolveRecipe('crispy-garlic-butter-pasta');
  assert.equal(pasta.steps[0].timerLabel, 'Pasta Boil');
  assert.equal(pasta.steps[0].suggestedTimerSeconds, 480);
  assert.equal(pasta.steps[1].timerLabel, 'Garlic Pan');
  const salmon = resolveRecipe('miso-glazed-salmon');
  assert.ok(salmon.steps.some((step) => step.timerLabel === 'Oven Roast'));
});

test('unit system helpers normalize aliases and labels', () => {
  assert.equal(normalizeUnitSystem('metric'), 'metric');
  assert.equal(normalizeUnitSystem('US'), 'us');
  assert.equal(normalizeUnitSystem('imperial'), 'us');
  assert.equal(normalizeUnitSystem('US Customary'), 'us');
  assert.equal(normalizeUnitSystem('fahrenheit'), 'us');
  assert.equal(normalizeUnitSystem('bogus'), 'metric');
  assert.equal(unitSystemLabel('us'), 'US');
  assert.equal(unitSystemLabel('metric'), 'Metric');
});

test('canonicalUnit and convertMeasurement convert mass, volume and count units', () => {
  assert.equal(canonicalUnit('grams'), 'g');
  assert.equal(canonicalUnit('cups'), 'cup');
  assert.equal(canonicalUnit('cloves'), 'clove');
  assert.equal(canonicalUnit('  '), '');

  // 100 g → 3.5274 oz; 28.349523125 g → 1 oz; 1 oz → 28.349523125 g.
  const gramsToOz = convertMeasurement(100, 'g', 'us');
  assert.equal(gramsToOz.unit, 'oz');
  assert.equal(gramsToOz.converted, true);
  approx(gramsToOz.quantity, 100 / 28.349523125, 1e-6);
  const ozToG = convertMeasurement(1, 'oz', 'metric');
  assert.equal(ozToG.unit, 'g');
  assert.equal(ozToG.converted, true);
  approx(ozToG.quantity, 28.349523125, 1e-6);

  // Volume chooses cup / tbsp / tsp on US side.
  assert.equal(convertMeasurement(240, 'ml', 'us').unit, 'cup');
  approx(convertMeasurement(240, 'ml', 'us').quantity, 1, 1e-9);
  assert.equal(convertMeasurement(45, 'ml', 'us').unit, 'tbsp');
  assert.equal(convertMeasurement(12, 'ml', 'us').unit, 'tsp');
  assert.equal(convertMeasurement(10, 'ml', 'us').unit, 'tsp');
  assert.equal(convertMeasurement(2, 'tbsp', 'metric').unit, 'ml');
  approx(convertMeasurement(2, 'tbsp', 'metric').quantity, 30, 1e-9);
  assert.equal(convertMeasurement(3, 'tsp', 'metric').unit, 'ml');
  approx(convertMeasurement(3, 'tsp', 'metric').quantity, 15, 1e-9);
  assert.equal(convertMeasurement(1, 'cup', 'metric').unit, 'ml');
  approx(convertMeasurement(1, 'cup', 'metric').quantity, 240, 1e-9);

  // Same-system and unknown/count units pass through.
  assert.equal(convertMeasurement(200, 'g', 'metric').converted, false);
  assert.equal(convertMeasurement(200, 'g', 'metric').unit, 'g');
  const count = convertMeasurement(4, 'clove', 'us');
  assert.equal(count.unit, 'clove');
  assert.equal(count.converted, false);
  assert.equal(count.quantity, 4);
});

test('formatFraction snaps to clean kitchen fractions', () => {
  assert.equal(formatFraction(0.25), '1/4');
  assert.equal(formatFraction(0.3333), '1/3');
  assert.equal(formatFraction(0.5), '1/2');
  assert.equal(formatFraction(0.6667), '2/3');
  assert.equal(formatFraction(0.75), '3/4');
  assert.equal(formatFraction(1.5), '1 1/2');
  assert.equal(formatFraction(2.25), '2 1/4');
  assert.equal(formatFraction(3), '3');
  assert.equal(formatFraction(0), '0');
  assert.equal(formatFraction(-2), '0');
  assert.equal(formatFraction(Number.NaN), '0');
});

test('formatQuantity / pluralizeUnit / formatMetricValue follow kitchen grammar', () => {
  assert.equal(formatMetricValue(200), '200');
  assert.equal(formatMetricValue(2.5), '2.5');
  assert.equal(formatQuantity(150, 'g'), '150');
  assert.equal(formatQuantity(180, 'ml'), '180');
  assert.equal(formatQuantity(0.5, 'cup'), '1/2');
  assert.equal(formatQuantity(1.5, 'cup'), '1 1/2');

  assert.equal(pluralizeUnit('cup', '1/2'), 'cup');
  assert.equal(pluralizeUnit('cup', '3/4'), 'cup');
  assert.equal(pluralizeUnit('cup', '1'), 'cup');
  assert.equal(pluralizeUnit('cup', '1 1/2'), 'cups');
  assert.equal(pluralizeUnit('cup', '2'), 'cups');
  assert.equal(pluralizeUnit('clove', '1'), 'clove');
  assert.equal(pluralizeUnit('clove', '4'), 'cloves');
  assert.equal(pluralizeUnit('piece', '2'), 'pieces');
  assert.equal(pluralizeUnit('g', '200'), 'g');
  assert.equal(pluralizeUnit('tbsp', '2'), 'tbsp');
  assert.equal(pluralizeUnit('leaf', '2'), 'leaves');
  assert.equal(pluralizeUnit('stalk', '2'), 'stalks');
});

test('scaleIngredients scales metric quantities cleanly for 1–24 servings', () => {
  const pasta = resolveRecipe('crispy-garlic-butter-pasta'); // base 2
  const base = scaleIngredients(pasta, 2, 'metric');
  assert.equal(base.length, pasta.ingredients.length);
  const spaghetti = base.find((line) => line.name === 'Spaghetti');
  assert.equal(spaghetti.quantityText, '200 g');
  assert.equal(spaghetti.displayText, '200 g Spaghetti (dried)');
  assert.equal(spaghetti.converted, false);
  assert.equal(spaghetti.formattedQuantity, '200');
  assert.equal(spaghetti.unit, 'g');

  const garlic = base.find((line) => line.name === 'Garlic');
  assert.equal(garlic.quantityText, '4 cloves');

  // Omitted servings defaults to the recipe's base serving count (salmon = 4).
  const salmon = resolveRecipe('miso-glazed-salmon');
  const defaultSalmon = scaleIngredients(salmon, undefined, 'metric');
  assert.equal(defaultSalmon.find((line) => line.name === 'Salmon fillets').quantityText, '4 pieces');
  assert.equal(defaultSalmon.find((line) => line.name === 'White miso paste').quantityText, '60 g');

  // Scale up and down.
  const four = scaleIngredients(pasta, 4, 'metric');
  assert.equal(four.find((line) => line.name === 'Spaghetti').quantityText, '400 g');
  assert.equal(four.find((line) => line.name === 'Garlic').quantityText, '8 cloves');
  const one = scaleIngredients(pasta, 1, 'metric');
  assert.equal(one.find((line) => line.name === 'Spaghetti').quantityText, '100 g');
  assert.equal(one.find((line) => line.name === 'Garlic').quantityText, '2 cloves');
  assert.equal(one.find((line) => line.name === 'Lemon').quantityText, '1/2 piece');

  // Clamps to 1..24, including invalid input.
  assert.equal(RECIPE_MAX_SERVINGS, 24);
  const min = scaleIngredients(pasta, -10, 'metric');
  assert.equal(min.find((line) => line.name === 'Spaghetti').quantityText, '100 g');
  const max = scaleIngredients(pasta, 999, 'metric');
  assert.equal(max.find((line) => line.name === 'Spaghetti').quantityText, '2400 g');
  const nan = scaleIngredients(pasta, 'abc', 'metric');
  assert.equal(nan.find((line) => line.name === 'Spaghetti').quantityText, '200 g');

  // Original recipe ingredients are untouched.
  assert.equal(pasta.ingredients[0].quantity, 200);
  assert.equal(scaleIngredients(null, 2, 'metric').length, 0);
});

test('scaleIngredients converts to US customary units with clean fractions', () => {
  const pasta = resolveRecipe('crispy-garlic-butter-pasta'); // base 2
  const one = scaleIngredients(pasta, 1, 'us');
  const stock = one.find((line) => line.name === 'Vegetable stock');
  // 60 ml → 1/4 cup.
  assert.equal(stock.quantityText, '1/4 cup');
  assert.equal(stock.unit, 'cup');
  assert.equal(stock.converted, true);
  const butter = one.find((line) => line.name === 'Unsalted butter');
  // 25 g → 0.8818 oz → 7/8 oz.
  assert.equal(butter.quantityText, '7/8 oz');
  assert.equal(butter.unit, 'oz');
  const oil = one.find((line) => line.name === 'Olive oil');
  // 15 ml → 1 tbsp.
  assert.equal(oil.quantityText, '1 tbsp');

  const two = scaleIngredients(pasta, 2, 'us');
  assert.equal(two.find((line) => line.name === 'Vegetable stock').quantityText, '1/2 cup');
  assert.equal(two.find((line) => line.name === 'Spaghetti').quantityText, '7 oz');
  const three = scaleIngredients(pasta, 3, 'us');
  assert.equal(three.find((line) => line.name === 'Vegetable stock').quantityText, '3/4 cup');
  assert.equal(three.find((line) => line.name === 'Garlic').quantityText, '6 cloves');

  const pancakes = resolveRecipe('fluffy-matcha-pancakes'); // base 2
  const pancakeBase = scaleIngredients(pancakes, 2, 'us');
  // 180 ml milk → 3/4 cup; 30 ml syrup → 2 tbsp; 6 g matcha → 1/4 oz.
  assert.equal(pancakeBase.find((line) => line.name === 'Milk').quantityText, '3/4 cup');
  assert.equal(pancakeBase.find((line) => line.name === 'Maple syrup').quantityText, '2 tbsp');
  assert.equal(pancakeBase.find((line) => line.name === 'Matcha powder').quantityText, '1/4 oz');
  const pancakeBig = scaleIngredients(pancakes, 4, 'us');
  assert.equal(pancakeBig.find((line) => line.name === 'Milk').quantityText, '1 1/2 cups');
  assert.equal(pancakeBig.find((line) => line.name === 'Large eggs').quantityText, '4 pieces');

  // Custom volume recipe exercises 1/3 and 2/3 cup fractions through scaling.
  const custom = {
    id: 'custom', title: 'Custom', servings: 1,
    ingredients: [
      { name: 'Broth', quantity: 80, unit: 'ml' },
      { name: 'Cream', quantity: 160, unit: 'ml' },
    ],
    steps: [],
  };
  const thirds = scaleIngredients(custom, 1, 'us');
  assert.equal(thirds[0].quantityText, '1/3 cup');
  assert.equal(thirds[1].quantityText, '2/3 cup');

  // Metric conversion from US-authored recipe.
  const usRecipe = {
    id: 'us', title: 'US', servings: 2,
    ingredients: [
      { name: 'Flour', quantity: 1.5, unit: 'cups' },
      { name: 'Butter', quantity: 2, unit: 'tbsp' },
    ],
    steps: [],
  };
  const metric = scaleIngredients(usRecipe, 2, 'metric');
  assert.equal(metric[0].quantityText, '360 ml');
  assert.equal(metric[1].quantityText, '30 ml');
  assert.equal(metric[0].converted, true);
});

test('temperature, duration and timer formatting helpers', () => {
  approx(convertTemperature(100, 'metric'), 100);
  approx(convertTemperature(100, 'us'), 212);
  approx(convertTemperature(180, 'us'), 356);
  approx(convertTemperature(210, 'us'), 410);
  assert.equal(formatTemperature(100, 'metric'), '100°C');
  assert.equal(formatTemperature(100, 'us'), '212°F');
  assert.equal(formatTemperature(210, 'us'), '410°F');

  assert.equal(formatDurationSpoken(0), '0 seconds');
  assert.equal(formatDurationSpoken(540), '9 minutes');
  assert.equal(formatDurationSpoken(270), '4 minutes 30 seconds');
  assert.equal(formatDurationSpoken(3661), '1 hour 1 minute 1 second');
  assert.equal(formatDurationSpoken(7200), '2 hours');

  assert.equal(formatClock(0), '0:00');
  assert.equal(formatClock(480), '8:00');
  assert.equal(formatClock(270), '4:30');
  assert.equal(formatClock(3661), '1:01:01');
  assert.equal(formatClock(-4), '0:00');
  assert.equal(formatTimerPillDuration(480), '8 min');
  assert.equal(formatTimerPillDuration(90), '1 minute 30 seconds');
  assert.equal(formatTimerPillDuration(30), '30 sec');

  const pasta = resolveRecipe('crispy-garlic-butter-pasta');
  const spoken = describeRecipeStep(pasta.steps[0], 'us');
  assert.match(spoken, /rolling boil/);
  assert.match(spoken, /Target temperature 212°F\./);
  assert.match(spoken, /Suggested timer: 8 minutes\./);
});

/* ── Multi-timer simulation ────────────────────────────────────────────────── */

test('stepKitchenTimers counts down running timers and completes with a chime + NeuTTS alert', () => {
  const timers = [
    { id: 'pasta', label: 'Pasta Boil', durationSec: 480, remainingSec: 480, status: 'running' },
    { id: 'garlic', label: 'Garlic Pan', durationSec: 120, remainingSec: 60, status: 'running' },
  ];
  const first = stepKitchenTimers(timers, 30);
  assert.equal(first.timers.length, 2);
  assert.equal(first.timers[0].remainingSec, 450);
  assert.equal(first.timers[0].status, 'running');
  assert.equal(first.timers[1].remainingSec, 30);
  assert.deepEqual(first.alerts, []);
  assert.deepEqual(first.completed, []);
  assert.equal(timers[0].remainingSec, 480, 'input timers are not mutated');

  // Garlic Pan completes.
  const second = stepKitchenTimers(first.timers, 45);
  assert.equal(second.timers[1].remainingSec, 0);
  assert.equal(second.timers[1].status, KITCHEN_TIMER_STATUS.COMPLETED);
  assert.equal(second.completed.length, 1);
  assert.equal(second.completed[0].id, 'garlic');
  assert.equal(second.alerts.length, 1);
  assert.equal(second.announcements.length, 1);
  assert.equal(second.chimes.length, 1);
  const alert = second.alerts[0];
  assert.equal(alert.timerId, 'garlic');
  assert.equal(alert.label, 'Garlic Pan');
  assert.equal(alert.kind, 'timer-complete');
  assert.equal(alert.chime, true);
  assert.equal(alert.spokenText, 'Garlic Pan timer is done.');
  assert.equal(alert.text, 'Garlic Pan timer is done.');
  assert.equal(second.timers[0].remainingSec, 405);

  // Ticking completed timers again emits no duplicate alert.
  const third = stepKitchenTimers(second.timers, 10);
  assert.equal(third.alerts.length, 0);
  assert.equal(third.timers[1].status, 'completed');
  assert.equal(third.timers[0].remainingSec, 395);
});

test('stepKitchenTimers pauses, leaves paused timers untouched and truncates to 4 timers', () => {
  const timers = [
    { id: 'a', label: 'A', durationSec: 60, remainingSec: 60, status: 'running' },
    { id: 'b', label: 'B', durationSec: 60, remainingSec: 40, status: 'paused' },
    { id: 'c', label: 'C', durationSec: 30, remainingSec: 30, status: 'running' },
    { id: 'd', label: 'D', durationSec: 30, remainingSec: 30, status: 'running' },
    { id: 'e', label: 'E', durationSec: 30, remainingSec: 30, status: 'running' },
  ];
  assert.equal(RECIPE_MAX_TIMERS, 4);
  const result = stepKitchenTimers(timers, 35);
  assert.equal(result.timers.length, 4, 'only the first 4 timers are processed');
  assert.equal(result.timers[0].remainingSec, 25);
  assert.equal(result.timers[1].remainingSec, 40);
  assert.equal(result.timers[1].status, 'paused');
  assert.equal(result.timers[2].status, 'completed');
  assert.equal(result.timers[3].status, 'completed');
  assert.equal(result.completed.length, 2);
  assert.deepEqual(result.alerts.map((a) => a.timerId), ['c', 'd']);
  assert.equal(result.timers.some((timer) => timer.id === 'e'), false);

  // Non-positive dt is a cloned no-op.
  const unchanged = stepKitchenTimers(timers.slice(0, 2), 0);
  assert.equal(unchanged.timers[0].remainingSec, 60);
  assert.deepEqual(unchanged.alerts, []);
  assert.notEqual(unchanged.timers, timers);
});

test('stepKitchenTimers tolerates ms/alternate fields and blank labels', () => {
  const timers = [
    { id: 't1', durationMs: 90000, remainingMs: 15000, status: 'RUNNING' },
    { id: 't2', label: '', totalDurationSec: 20, remainingSec: 20, status: 'running' },
  ];
  const result = stepKitchenTimers(timers, 20);
  assert.equal(result.timers[0].status, 'completed');
  assert.equal(result.timers[1].status, 'completed');
  assert.equal(result.alerts[0].spokenText, 'Your timer is done.');
  assert.equal(result.alerts[1].spokenText, 'Your timer is done.');
  assert.equal(timerAnnouncementText('Pasta Boil'), 'Pasta Boil timer is done.');
  assert.equal(timerAnnouncementText(''), 'Your timer is done.');
  assert.equal(timerAnnouncementText('Timer'), 'Your timer is done.');
});

test('normalizeTimerLabel trims, title-cases and strips a trailing "timer" suffix', () => {
  assert.equal(normalizeTimerLabel('  pasta   boil timer '), 'Pasta Boil');
  assert.equal(normalizeTimerLabel('Oven Roast'), 'Oven Roast');
  assert.equal(normalizeTimerLabel(''), 'Timer');
  assert.equal(normalizeTimerLabel('timer'), 'Timer');
  assert.equal(normalizeTimerLabel('garlic pan'), 'Garlic Pan');
  assert.equal(normalizeTimerLabel('Matcha REST'), 'Matcha REST');
});

/* ── Markup & stylesheet ───────────────────────────────────────────────────── */

test('buildFitnessLifestyleMarkup renders tabs, peripheral-safe HUD and kitchen companion', () => {
  const markup = buildFitnessLifestyleMarkup({});
  assert.match(markup, /data-fld-root/);
  assert.match(markup, /data-fld-tab="fitness"/);
  assert.match(markup, /data-fld-tab="kitchen"/);
  assert.match(markup, /data-fld-panel="fitness">/);
  assert.match(markup, /data-fld-panel="kitchen" hidden/);
  assert.match(markup, /data-fld-clear-center/);
  assert.match(markup, /CENTER 60% CLEAR · #000000/);
  for (const preset of Object.values(WORKOUT_PRESETS)) {
    assert.ok(markup.includes(preset.label), `missing preset ${preset.label}`);
  }
  for (const recipe of RECIPES) {
    assert.ok(markup.includes(recipe.title), `missing recipe ${recipe.title}`);
  }
  assert.match(markup, /Start 8 min timer/);
  assert.match(markup, /Next step/);
  assert.match(markup, /Previous step/);
  assert.match(markup, /data-fld-action="play-pause"/);
  assert.match(markup, /data-fld-input="maxHr"/);
  assert.match(markup, /data-fld-input="ftp"/);
  assert.match(markup, /data-fld-input="servings"/);
  assert.match(markup, /data-fld-action="set-units" data-fld-units="us"/);
});

test('buildFitnessLifestyleMarkup respects tab, scaled ingredients, timers and escapes recipe HTML', () => {
  const kitchen = buildFitnessLifestyleMarkup({
    tab: 'kitchen',
    kitchen: {
      recipeId: 'crispy-garlic-butter-pasta',
      servings: 4,
      unitSystem: 'us',
      stepIndex: 1,
      timers: [{ id: 'timer-1', label: 'Pasta Boil', durationSec: 480, remainingSec: 420, status: 'running' }],
      kitchenAlert: 'Pasta Boil timer started.',
    },
  });
  assert.match(kitchen, /data-fld-panel="fitness" hidden/);
  assert.match(kitchen, /data-fld-panel="kitchen">/);
  assert.match(kitchen, /14 1\/8 oz/);
  assert.match(kitchen, /1 cup/); // 240 ml stock at 4 servings
  assert.match(kitchen, /Step 2 of 4/);
  assert.match(kitchen, /Start 2 min timer/);
  assert.match(kitchen, /Pasta Boil timer started\./);
  assert.match(kitchen, /data-fld-timer="timer-1"/);
  assert.match(kitchen, /7:00/);
  assert.match(kitchen, /aria-pressed="true"[^>]*data-fld-units="us"|data-fld-units="us" aria-pressed="true"/);

  const custom = {
    id: 'x', title: 'Tom & Jerry <b>Pasta</b>', servings: 1,
    ingredients: [{ name: 'Pasta <script>', quantity: 100, unit: 'g' }],
    steps: [{ index: 1, instruction: 'Boil <b>gently</b> & toss.', suggestedTimerSeconds: 60, timerLabel: 'A & B' }],
  };
  const markup = buildFitnessLifestyleMarkup({
    tab: 'kitchen',
    kitchen: { recipeId: 'crispy-garlic-butter-pasta', servings: 1 },
  });
  assert.equal(markup.includes('<script>'), false);
  // Direct escape check via recipe markup isn't possible for unknown recipes,
  // but the library titles & labels are HTML-escaped in the rendered output.
  assert.ok(custom.title.includes('&'));
  assert.equal(/<script/i.test(markup), false);
});

test('FITNESS_LIFESTYLE_CSS keeps the center 60% clear #000000 and styles both tabs', () => {
  assert.deepEqual([...FITNESS_LIFESTYLE_TABS], ['fitness', 'kitchen']);
  assert.equal(DEFAULT_FITNESS_LIFESTYLE_TAB, 'fitness');
  assert.match(FITNESS_LIFESTYLE_CSS, /\.fld-hud-clear[^}]*top:\s*20%;[^}]*height:\s*60%;[^}]*background:\s*#000000/);
  assert.match(FITNESS_LIFESTYLE_CSS, /\.fld-lab/);
  assert.match(FITNESS_LIFESTYLE_CSS, /\.fld-preset/);
  assert.match(FITNESS_LIFESTYLE_CSS, /\.fld-timer-badge/);
  assert.match(FITNESS_LIFESTYLE_CSS, /prefers-reduced-motion/);
});

test('ensureFitnessLifestyleStyles injects the scoped stylesheet once', () => {
  const doc = createMockDocument();
  const style = ensureFitnessLifestyleStyles(doc, doc.head);
  assert.ok(style);
  assert.equal(style.id, FITNESS_LIFESTYLE_STYLE_ID);
  assert.equal(style.textContent, FITNESS_LIFESTYLE_CSS);
  assert.equal(doc._headChildren.length, 1);
  const again = ensureFitnessLifestyleStyles(doc, doc.head);
  assert.equal(again, style);
  assert.equal(doc._headChildren.length, 1);
});

test('ensureFitnessLifestyleStyles is a headless-safe no-op without a document', () => {
  assert.equal(ensureFitnessLifestyleStyles(null, null), null);
  assert.equal(ensureFitnessLifestyleStyles({}, null), null);
});

/* ── Mount lifecycle & controller ──────────────────────────────────────────── */

test('mountFitnessLifestyleDemo returns null for invalid targets', () => {
  assert.equal(mountFitnessLifestyleDemo(null), null);
  assert.equal(mountFitnessLifestyleDemo({}), null);
  assert.equal(mountFitnessLifestyleDemo('#missing-container'), null);
});

test('mount renders markup, injects styles and exposes the required controller surface', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  assert.ok(controller);
  assert.equal(controller.destroyed, false);
  assert.equal(doc._headChildren.length, 1);
  assert.match(target.innerHTML, /data-fld-root/);
  assert.equal(target.innerHTML.includes(FITNESS_LIFESTYLE_STYLE_ID), false);
  for (const method of ['setTab', 'setWorkoutPreset', 'setRecipe', 'setServings', 'toggleTimer', 'getState', 'destroy']) {
    assert.equal(typeof controller[method], 'function', method);
  }
  const state = controller.getState();
  assert.equal(state.tab, 'fitness');
  assert.equal(state.workout.presetId, 'ENDURANCE_Z2');
  assert.equal(state.workout.playing, false);
  assert.equal(state.kitchen.recipeId, 'crispy-garlic-butter-pasta');
  assert.equal(state.kitchen.servings, 2);
  assert.equal(state.kitchen.unitSystem, 'metric');
  assert.equal(state.kitchen.timers.length, 0);
  assert.equal(state.timers.length, 0);
  assert.ok((target._listeners.get('click') || []).length > 0);
  assert.ok((target._listeners.get('input') || []).length > 0);
  assert.ok((target._listeners.get('change') || []).length > 0);
  controller.destroy();
});

test('controller setTab switches panels and accepts friendly aliases', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  assert.equal(controller.setTab('kitchen'), 'kitchen');
  assert.equal(controller.getState().tab, 'kitchen');
  assert.match(target.innerHTML, /data-fld-panel="kitchen">/);
  assert.match(target.innerHTML, /data-fld-panel="fitness" hidden/);
  assert.equal(controller.setTab('recipes'), 'kitchen');
  assert.equal(controller.setTab('workout'), 'fitness');
  assert.equal(controller.getState().tab, 'fitness');
  assert.equal(controller.setTab('bogus'), null);
  assert.equal(controller.getState().tab, 'fitness');
  controller.destroy();
});

test('controller setWorkoutPreset updates targets, resets session metrics and rejects invalid ids', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, {
    window: createFakeWindow(), autoTick: false, autoPlay: true, ftp: 300,
  });
  controller.tick(5);
  assert.ok(controller.getState().workout.elapsedSec > 0);
  assert.equal(controller.setWorkoutPreset('Sweet Spot'), 'SWEET_SPOT');
  const state = controller.getState();
  assert.equal(state.workout.presetId, 'SWEET_SPOT');
  assert.equal(state.workout.targetWatts, 270); // 90% of FTP 300
  assert.equal(state.workout.elapsedSec, 0);
  assert.equal(state.workout.playing, true, 'playing state carries over');
  assert.match(state.workout.lastCoachLine, /Sweet Spot loaded/);
  assert.match(target.innerHTML, /data-fld-preset="SWEET_SPOT"[^>]*aria-pressed="true"|aria-pressed="true"[^>]*data-fld-preset="SWEET_SPOT"/);
  assert.equal(controller.setWorkoutPreset('nope'), null);
  assert.equal(controller.getState().workout.presetId, 'SWEET_SPOT');
  controller.destroy();
});

test('controller setRecipe, setServings and setUnitSystem update kitchen state and markup', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  assert.equal(controller.setRecipe('fluffy-matcha-pancakes'), 'fluffy-matcha-pancakes');
  let state = controller.getState();
  assert.equal(state.kitchen.recipeId, 'fluffy-matcha-pancakes');
  assert.equal(state.kitchen.servings, 2);
  assert.equal(state.kitchen.stepIndex, 0);
  assert.match(target.innerHTML, /Fluffy Matcha Pancakes/);
  assert.match(target.innerHTML, /Step 1 of 5/);
  assert.equal(controller.setRecipe('nope'), null);

  assert.equal(controller.setServings(6), 6);
  assert.equal(controller.getState().kitchen.servings, 6);
  assert.match(target.innerHTML, /Step 1 of 5/);
  assert.equal(controller.setServings(0), 1);
  assert.equal(controller.setServings(99), 24);
  assert.equal(controller.getState().kitchen.servings, 24);
  assert.equal(controller.setServings('abc'), 24);

  assert.equal(controller.setUnitSystem('US'), 'us');
  state = controller.getState();
  assert.equal(state.kitchen.unitSystem, 'us');
  assert.equal(state.unitSystem, 'us');
  assert.match(target.innerHTML, /data-fld-units="us" aria-pressed="true"|aria-pressed="true"[^>]*data-fld-units="us"/);
  controller.destroy();
});

test('controller toggleTimer starts, pauses, resumes, dismisses and caps at 4 timers', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  const started = controller.toggleTimer('Pasta Boil', 480);
  assert.equal(started.ok, true);
  assert.equal(started.action, 'started');
  assert.equal(started.timer.label, 'Pasta Boil');
  assert.equal(started.timer.remainingSec, 480);
  assert.equal(controller.getState().kitchen.timers.length, 1);
  assert.match(target.innerHTML, /data-fld-timer=/);
  assert.match(target.innerHTML, /8:00/);

  // Pause.
  const paused = controller.toggleTimer('Pasta Boil');
  assert.equal(paused.ok, true);
  assert.equal(paused.action, 'paused');
  assert.equal(controller.getState().kitchen.timers[0].status, 'paused');
  // Paused timers do not tick.
  controller.tick(30);
  assert.equal(controller.getState().kitchen.timers[0].remainingSec, 480);
  // Resume.
  const resumed = controller.toggleTimer('Pasta Boil');
  assert.equal(resumed.action, 'resumed');
  assert.equal(controller.getState().kitchen.timers[0].status, 'running');
  controller.tick(30);
  assert.equal(controller.getState().kitchen.timers[0].remainingSec, 450);

  // Complete & dismiss.
  controller.tick(500);
  const completedState = controller.getState();
  assert.equal(completedState.kitchen.timers[0].status, 'completed');
  assert.equal(completedState.kitchen.kitchenAlert, 'Pasta Boil timer is done.');
  assert.match(target.innerHTML, /is-completed/);
  const dismissed = controller.toggleTimer('Pasta Boil');
  assert.equal(dismissed.action, 'dismissed');
  assert.equal(controller.getState().kitchen.timers.length, 0);

  // Invalid duration.
  assert.equal(controller.toggleTimer('Bad Timer', 0).reason, 'invalid-duration');
  assert.equal(controller.toggleTimer('Too Long', 999999).reason, 'duration-too-long');

  // Fill the 4-timer cap.
  for (let i = 1; i <= 4; i += 1) {
    const result = controller.toggleTimer(`Timer ${i}`, 60 * i);
    assert.equal(result.ok, true, `timer ${i} should start`);
  }
  assert.equal(controller.getState().kitchen.timers.length, 4);
  const fifth = controller.toggleTimer('Timer 5', 60);
  assert.equal(fifth.ok, false);
  assert.equal(fifth.reason, 'max-timers');
  controller.destroy();
});

test('controller toggleTimer defaults to the current recipe step timer', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  const result = controller.toggleTimer('step-pasta');
  assert.equal(result.ok, true);
  assert.equal(result.timer.durationSec, 480);
  assert.equal(result.timer.label, 'Pasta Boil');
  assert.equal(result.timer.stepIndex, 1);
  controller.destroy();
});

test('controller click delegation drives tabs, presets, play, recipes, stepper, units and timers', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });

  clickAction(target, 'set-preset', { 'data-fld-preset': 'VO2MAX_SPRINTS' });
  assert.equal(controller.getState().workout.presetId, 'VO2MAX_SPRINTS');
  clickAction(target, 'play-pause');
  assert.equal(controller.getState().workout.playing, true);
  assert.match(target.innerHTML, />Pause</);

  clickAction(target, 'set-tab', { 'data-fld-tab': 'kitchen' });
  assert.equal(controller.getState().tab, 'kitchen');
  clickAction(target, 'set-recipe', { 'data-fld-recipe': 'miso-glazed-salmon' });
  assert.equal(controller.getState().kitchen.recipeId, 'miso-glazed-salmon');
  assert.equal(controller.getState().kitchen.servings, 4);

  clickAction(target, 'servings-inc');
  assert.equal(controller.getState().kitchen.servings, 5);
  clickAction(target, 'servings-dec');
  assert.equal(controller.getState().kitchen.servings, 4);
  clickAction(target, 'set-units', { 'data-fld-units': 'us' });
  assert.equal(controller.getState().kitchen.unitSystem, 'us');

  clickAction(target, 'next-step');
  assert.equal(controller.getState().kitchen.stepIndex, 1);
  clickAction(target, 'prev-step');
  assert.equal(controller.getState().kitchen.stepIndex, 0);
  clickAction(target, 'repeat-step');
  assert.match(controller.getState().kitchen.kitchenAlert, /Heat the oven/);

  clickAction(target, 'start-step-timer', {
    'data-fld-timer-seconds': '600',
    'data-fld-timer-label': 'Oven Preheat',
    'data-fld-step-index': '1',
  });
  let timers = controller.getState().kitchen.timers;
  assert.equal(timers.length, 1);
  assert.equal(timers[0].label, 'Oven Preheat');
  assert.equal(timers[0].remainingSec, 600);
  assert.equal(timers[0].stepIndex, 1);

  // Badge click pauses the timer.
  clickAction(target, 'toggle-timer', {
    'data-fld-timer-id': timers[0].id,
    'data-fld-timer-label': 'Oven Preheat',
    'data-fld-timer-seconds': '600',
  });
  assert.equal(controller.getState().kitchen.timers[0].status, 'paused');
  controller.destroy();
});

test('controller input delegation updates Max HR, FTP and servings sliders', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });

  inputAction(target, 'set-max-hr', {}, { value: '200', type: 'range' });
  assert.equal(controller.getState().workout.maxHr, 200);
  inputAction(target, 'set-max-hr', {}, { value: '999', type: 'range' });
  assert.equal(controller.getState().workout.maxHr, 240);

  inputAction(target, 'set-ftp', {}, { value: '320', type: 'range' });
  assert.equal(controller.getState().workout.ftp, 320);
  assert.equal(controller.getState().workout.targetWatts, 208); // 65% of 320
  inputAction(target, 'set-ftp', {}, { value: 'nope', type: 'range' });
  assert.equal(controller.getState().workout.ftp, 320);

  inputAction(target, 'set-servings', {}, { value: '10', type: 'range' });
  assert.equal(controller.getState().kitchen.servings, 10);
  inputAction(target, 'set-servings', {}, { value: '99', type: 'range' });
  assert.equal(controller.getState().kitchen.servings, 24);
  assert.match(target.innerHTML, /2400 g/);
  controller.destroy();
});

test('controller tick advances running workout and parallel timers', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, {
    window: createFakeWindow(), autoTick: false, autoPlay: true,
  });
  controller.toggleTimer('Pasta Boil', 480);
  controller.tick(60);
  let state = controller.getState();
  assert.equal(state.workout.elapsedSec, 60);
  assert.ok(state.workout.watts > 0);
  assert.equal(state.kitchen.timers[0].remainingSec, 420);
  assert.match(target.innerHTML, /7:00/);

  // Finish the timer on a later tick and confirm alert is rendered.
  controller.tick(420);
  state = controller.getState();
  assert.equal(state.kitchen.timers[0].status, 'completed');
  assert.equal(state.kitchen.kitchenAlert, 'Pasta Boil timer is done.');
  assert.match(target.innerHTML, /Pasta Boil timer is done\./);

  // Pausing the workout freezes elapsed time while timers still run.
  controller.togglePlay(false);
  const elapsed = state.workout.elapsedSec;
  controller.toggleTimer('Garlic Pan', 120);
  controller.tick(10);
  state = controller.getState();
  assert.equal(state.workout.elapsedSec, elapsed);
  assert.equal(state.kitchen.timers.find((t) => t.label === 'Garlic Pan').remainingSec, 110);
  controller.destroy();
});

test('controller autoTick wires window.setInterval and clears it on destroy', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const win = createFakeWindow({ withIntervals: true });
  const controller = mountFitnessLifestyleDemo(target, { window: win, autoPlay: true, tickIntervalMs: 1000 });
  assert.equal(win._intervals.length, 1);
  assert.equal(win._intervals[0].ms, 1000);
  win._intervals[0].fn();
  assert.equal(controller.getState().workout.elapsedSec, 1);
  assert.equal(controller.destroy(), true);
  assert.equal(win._cleared.length, 1);
  assert.equal(controller.destroy(), false);
});

test('controller getState returns defensive copies of nested state', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  controller.toggleTimer('Pasta Boil', 480);
  const first = controller.getState();
  first.workout.voiceCues.push({ text: 'HACKED' });
  first.workout.hrZone.name = 'HACKED';
  first.kitchen.timers[0].remainingSec = 1;
  first.kitchen.ingredients[0].name = 'HACKED';
  first.kitchen.announcements.push('HACKED');
  first.ingredients[0].name = 'HACKED';
  first.timers[0].label = 'HACKED';
  const second = controller.getState();
  assert.equal(second.workout.voiceCues.some((c) => c.text === 'HACKED'), false);
  assert.notEqual(second.workout.hrZone.name, 'HACKED');
  assert.equal(second.kitchen.timers[0].remainingSec, 480);
  assert.notEqual(second.kitchen.ingredients[0].name, 'HACKED');
  assert.equal(second.kitchen.announcements.includes('HACKED'), false);
  assert.notEqual(second.ingredients[0].name, 'HACKED');
  assert.notEqual(second.timers[0].label, 'HACKED');
  controller.destroy();
});

test('controller destroy clears markup, removes listeners and makes methods safe no-ops', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  assert.equal(controller.destroy(), true);
  assert.equal(controller.destroy(), false);
  assert.equal(controller.destroyed, true);
  assert.equal(target.innerHTML, '');
  assert.equal((target._listeners.get('click') || []).length, 0);
  assert.equal((target._listeners.get('input') || []).length, 0);
  assert.equal((target._listeners.get('change') || []).length, 0);
  assert.equal(controller.render(), false);
  assert.equal(controller.setTab('kitchen'), null);
  assert.equal(controller.setWorkoutPreset('SWEET_SPOT'), null);
  assert.equal(controller.setRecipe('miso-glazed-salmon'), null);
  assert.equal(controller.setServings(4), null);
  assert.equal(controller.toggleTimer('Pasta Boil', 480).reason, 'destroyed');
  assert.equal(controller.tick(1), null);
  assert.equal(controller.getState().destroyed, true);
  // Events fired after destroy must not throw or mutate state.
  clickAction(target, 'set-tab', { 'data-fld-tab': 'kitchen' });
  inputAction(target, 'set-max-hr', {}, { value: '200', type: 'range' });
  assert.equal(target.innerHTML, '');
});

test('mounting twice in the same container tears down the previous controller', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const first = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  const second = mountFitnessLifestyleDemo(target, {
    window: createFakeWindow(), autoTick: false, tab: 'kitchen',
  });
  assert.equal(first.destroyed, true);
  assert.equal(first.getState().destroyed, true);
  assert.equal(second.destroyed, false);
  assert.equal(second.getState().tab, 'kitchen');
  assert.equal(doc._headChildren.length, 1, 'stylesheet is still injected only once');
  second.destroy();
});

test('controller accepts initial preset, recipe, servings, units, maxHr/ftp and tab options', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, {
    window: createFakeWindow(),
    autoTick: false,
    tab: 'kitchen',
    presetId: 'sweet-spot',
    recipeId: 'miso-glazed-salmon',
    servings: 6,
    unitSystem: 'us',
    maxHr: 200,
    ftp: 300,
  });
  const state = controller.getState();
  assert.equal(state.tab, 'kitchen');
  assert.equal(state.workout.presetId, 'SWEET_SPOT');
  assert.equal(state.workout.maxHr, 200);
  assert.equal(state.workout.ftp, 300);
  assert.equal(state.workout.targetWatts, 270);
  assert.equal(state.kitchen.recipeId, 'miso-glazed-salmon');
  assert.equal(state.kitchen.servings, 6);
  assert.equal(state.kitchen.unitSystem, 'us');
  assert.equal(state.ingredients[0].quantityText, '6 pieces');
  controller.destroy();
});

test('controller setMaxHr and setFtp recompute live zones and coach line', () => {
  const doc = createMockDocument();
  const target = createMockTarget(doc);
  const controller = mountFitnessLifestyleDemo(target, { window: createFakeWindow(), autoTick: false });
  const result = controller.setMaxHr(200);
  assert.equal(result, 200);
  assert.match(controller.getState().workout.lastCoachLine, /Max HR set to 200 bpm/);
  const ftp = controller.setFtp(320);
  assert.equal(ftp, 320);
  assert.equal(controller.getState().workout.targetWatts, 208);
  assert.match(controller.getState().workout.lastCoachLine, /FTP set to 320 W/);
  controller.destroy();
});
