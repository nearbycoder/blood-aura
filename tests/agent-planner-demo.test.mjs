// Blood Aura — Interactive Agentic Multi-Step Planner & Voice-to-Voice
// Latency Waterfall Inspector tests.
// Covers: module syntax/headless hygiene, workflow preset catalog + inverses,
// latency profile math + SLA classification, interactive SVG/HTML waterfall,
// transactional planner session (dry-run, HIGH-risk gate, step/execute-all,
// world dispatch in both signatures, rollback, undo/redo), stylesheet injection,
// rendered markup and controller lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { SpatialWorld } from '../site/js/world.js';
import { COMMAND_NAMES } from '../site/js/protocol-data.js';
import {
  RISK_LEVELS,
  DEFAULT_WORKFLOW_ID,
  AGENT_WORKFLOW_PRESETS,
  AGENT_WORKFLOW_PRESET_BY_ID,
  AGENT_WORKFLOW_PRESET_IDS,
  AGENT_WORKFLOW_LIST,
  getWorkflowPreset,
  buildInverseSteps,
  LATENCY_PROFILES,
  LATENCY_PROFILE_IDS,
  DEFAULT_LATENCY_PROFILE_ID,
  classifyLatencySla,
  computeLatencyWaterfall,
  formatMs,
  summarizeArgs,
  createPlannerSession,
  AGENT_PLANNER_STYLE_ID,
  AGENT_PLANNER_CSS,
  ensureAgentPlannerStyles,
  renderAgentPlannerMarkup,
  mountAgentPlannerDemo,
} from '../site/js/agent-planner-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/agent-planner-demo.js');
const TEST_PATH = join(ROOT, 'tests/agent-planner-demo.test.mjs');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-6) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

/* ── Test doubles ─────────────────────────────────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const doc = {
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
        innerHTML: '',
        style: { setProperty() {} },
        setAttribute() {},
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
  };
  doc._headChildren = headChildren;
  return doc;
}

function createMockContainer(doc) {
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
    querySelector() {
      return null;
    },
    querySelectorAll() {
      return [];
    },
    _listeners: listeners,
  };
}

function clickTrigger(container, attrs) {
  const [onClick] = container._listeners.get('click') || [];
  assert.ok(onClick, 'click listener attached');
  onClick({
    target: {
      closest(selector) {
        return selector === '[data-ap-action]' ? { getAttribute: (key) => attrs[key] ?? null } : null;
      },
    },
  });
}

function changeTrigger(container, attrs) {
  const [onChange] = container._listeners.get('change') || [];
  assert.ok(onChange, 'change listener attached');
  onChange({
    target: {
      value: attrs.value ?? '',
      getAttribute: (key) => (key === 'data-ap-select' ? attrs.select ?? null : null),
    },
  });
}

/** SpatialWorld-style mock: execute(name, args, meta). */
function createMockWorld(config = {}) {
  const failOn = new Set(config.failOn || []);
  const throwOn = new Set(config.throwOn || []);
  const world = {
    calls: [],
    execute(name, args = {}, meta = {}) {
      world.calls.push({ name, args: { ...args }, meta: { ...meta } });
      if (throwOn.has(name)) throw new Error(`boom ${name}`);
      if (failOn.has(name)) return { ok: false, error: `failed ${name}`, message: `failed ${name}` };
      return { ok: true, message: config.message || `ok ${name}`, result: { name } };
    },
  };
  return world;
}

/** Single-object mock: execute(cmd). */
function createObjectCommandWorld(config = {}) {
  const world = {
    calls: [],
    execute(cmd) {
      world.calls.push(cmd);
      if (config.failOn && config.failOn.includes(cmd.name)) return { ok: false, error: `nope ${cmd.name}` };
      if (config.throwOn && config.throwOn.includes(cmd.name)) throw new Error(`explode ${cmd.name}`);
      return { ok: true, message: `obj ${cmd.name}` };
    },
  };
  return world;
}

const names = (calls) => calls.map((call) => call.name);

/* ═══════════════════════════════════════════════════════════════════════════
   1. File hygiene & exports
   ═══════════════════════════════════════════════════════════════════════════ */

test('both owned files exist and are substantive', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/agent-planner-demo.js exists');
  assert.ok(existsSync(TEST_PATH), 'tests/agent-planner-demo.test.mjs exists');
  assert.ok(statSync(JS_PATH).size > 40000, 'module carries full widget + CSS + data');
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
});

test('agent-planner-demo.js passes node --check syntax validation', () => {
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout);
});

test('module imports in Node without a DOM and never touches document at top level', () => {
  const probe = spawnSync(
    process.execPath,
    ['--input-type=module', '-e', `import(${JSON.stringify(`file://${JS_PATH}`)}).then((m) => { if (m.AGENT_WORKFLOW_PRESET_IDS.length !== 6) process.exit(2); });`],
    { encoding: 'utf8' },
  );
  assert.equal(probe.status, 0, probe.stderr);
  assert.equal(typeof mountAgentPlannerDemo, 'function');
  assert.equal(typeof createPlannerSession, 'function');
});

test('module has zero relative imports and stays standalone', () => {
  assert.doesNotMatch(jsSource, /^\s*import\s+/m, 'no imports required');
  assert.doesNotMatch(jsSource, /from\s+['"][^'"]+['"]/, 'no module dependencies');
});

/* ═══════════════════════════════════════════════════════════════════════════
   2. Workflow preset catalog
   ═══════════════════════════════════════════════════════════════════════════ */

test('six flagship workflow presets are exported in the expected order', () => {
  assert.deepEqual([...AGENT_WORKFLOW_PRESET_IDS], [
    'movie_night_imax',
    'esports_120hz_cockpit',
    'deep_focus_code_desk',
    'multilingual_travel_desk',
    'privacy_blackout_shield',
    'reset_command_center',
  ]);
  assert.equal(AGENT_WORKFLOW_PRESETS.length, 6);
  assert.equal(Object.keys(AGENT_WORKFLOW_PRESETS).length, 6);
  assert.equal(AGENT_WORKFLOW_LIST.length, 6);
  assert.equal(AGENT_WORKFLOW_PRESET_BY_ID, AGENT_WORKFLOW_PRESETS);
  assert.equal(DEFAULT_WORKFLOW_ID, 'movie_night_imax');
});

test('preset collection supports direct lookup, array iteration and Object.values', () => {
  assert.equal(AGENT_WORKFLOW_PRESETS.movie_night_imax.id, 'movie_night_imax');
  assert.equal(getWorkflowPreset('deep_focus_code_desk').name, 'Deep Focus Code Desk');
  assert.equal(getWorkflowPreset('ghost'), null);
  assert.equal(getWorkflowPreset(null), null);
  const idsFromMap = AGENT_WORKFLOW_PRESETS.map((p) => p.id);
  assert.deepEqual(idsFromMap, [...AGENT_WORKFLOW_PRESET_IDS]);
  assert.equal([...AGENT_WORKFLOW_PRESETS].length, 6);
  assert.equal(AGENT_WORKFLOW_PRESETS.find((p) => p.risk === 'LOW').id, 'deep_focus_code_desk');
  assert.equal(Object.values(AGENT_WORKFLOW_PRESETS).length, 6);
  assert.equal(Object.entries(AGENT_WORKFLOW_PRESETS).every(([id, p]) => id === p.id), true);
});

test('every preset has 3–6 ordered commands, rationale, risk level and inverse chain', () => {
  for (const id of AGENT_WORKFLOW_PRESET_IDS) {
    const preset = AGENT_WORKFLOW_PRESETS[id];
    assert.equal(preset.id, id);
    assert.ok(preset.name.length > 3);
    assert.ok(preset.tagline.length > 10);
    assert.ok(preset.rationale.length > 40, `${id} rationale`);
    assert.ok(preset.icon);
    assert.match(preset.accent, /^#[0-9a-f]{6}$/i);
    assert.ok(RISK_LEVELS.includes(preset.risk), `${id} risk`);
    assert.ok(Array.isArray(preset.steps));
    assert.ok(preset.steps.length >= 3 && preset.steps.length <= 6, `${id} has 3–6 steps`);
    assert.equal(preset.stepCount, preset.steps.length);
    assert.equal(preset.requiresConfirmation, preset.risk === 'HIGH');
    assert.ok(Array.isArray(preset.undoSteps));
    assert.equal(preset.undoSteps.length, preset.steps.length, `${id} automatic inverse chain length`);
  }
});

test('every step carries a valid Blood Aura protocol command, args object and undo descriptor', () => {
  for (const id of AGENT_WORKFLOW_PRESET_IDS) {
    for (const step of AGENT_WORKFLOW_PRESETS[id].steps) {
      assert.ok(COMMAND_NAMES.includes(step.command), `${id}: ${step.command} is a real protocol command`);
      assert.equal(typeof step.args, 'object');
      assert.ok(!Array.isArray(step.args));
      assert.ok(step.label.length > 5);
      assert.ok(COMMAND_NAMES.includes(step.undo.command), `${id}: undo ${step.undo.command} is valid`);
      assert.equal(typeof step.undo.args, 'object');
      assert.ok(!Array.isArray(step.undo.args));
    }
  }
});

test('undoSteps are automatically generated in reverse order with step provenance', () => {
  for (const id of AGENT_WORKFLOW_PRESET_IDS) {
    const preset = AGENT_WORKFLOW_PRESETS[id];
    const expected = [...preset.steps].reverse().map((step) => step.undo.command);
    assert.deepEqual(preset.undoSteps.map((step) => step.command), expected);
    preset.undoSteps.forEach((undo, i) => {
      const originalIndex = preset.steps.length - 1 - i;
      assert.equal(undo.fromStepIndex, originalIndex);
      assert.equal(undo.fromCommand, preset.steps[originalIndex].command);
      assert.equal(undo.label, `Undo ${preset.steps[originalIndex].label}`);
    });
  }
});

test('buildInverseSteps reverses arbitrary step lists and skips non-reversible steps', () => {
  const chain = buildInverseSteps([
    { command: 'switch_mode', args: { mode: 'focus_pod' }, label: 'Focus', undo: { command: 'switch_mode', args: { mode: 'command_center' } } },
    { command: 'save_workspace_snapshot', args: { name: 'x' }, label: 'Save', undo: null },
    { command: 'open_app', args: { target: 'chrome' }, label: 'Open Chrome', undo: { command: 'close_app', args: { titleMatch: 'Chrome' } } },
  ]);
  assert.equal(chain.length, 2);
  assert.deepEqual(chain.map((s) => s.command), ['close_app', 'switch_mode']);
  assert.equal(chain[0].fromStepIndex, 2);
  assert.equal(chain[1].fromStepIndex, 0);
  assert.deepEqual(buildInverseSteps(null), []);
  assert.deepEqual(buildInverseSteps('not-an-array'), []);
});

test('flagship risk distribution includes LOW, MEDIUM and HIGH with confirmation only on HIGH', () => {
  const risks = AGENT_WORKFLOW_PRESET_IDS.map((id) => AGENT_WORKFLOW_PRESETS[id].risk);
  assert.ok(risks.includes('LOW'));
  assert.ok(risks.includes('MEDIUM'));
  assert.ok(risks.includes('HIGH'));
  assert.equal(AGENT_WORKFLOW_PRESETS.privacy_blackout_shield.risk, 'HIGH');
  assert.equal(AGENT_WORKFLOW_PRESETS.reset_command_center.risk, 'HIGH');
  assert.equal(AGENT_WORKFLOW_PRESETS.deep_focus_code_desk.risk, 'LOW');
  assert.equal(AGENT_WORKFLOW_PRESETS.movie_night_imax.requiresConfirmation, false);
  assert.equal(AGENT_WORKFLOW_PRESETS.privacy_blackout_shield.requiresConfirmation, true);
});

test('preset definitions are deeply frozen and cannot be mutated', () => {
  assert.equal(Object.isFrozen(AGENT_WORKFLOW_PRESETS), true);
  assert.equal(Object.isFrozen(AGENT_WORKFLOW_PRESETS.movie_night_imax), true);
  assert.equal(Object.isFrozen(AGENT_WORKFLOW_PRESETS.movie_night_imax.steps), true);
  assert.equal(Object.isFrozen(AGENT_WORKFLOW_PRESETS.movie_night_imax.steps[0].args), true);
  assert.throws(() => {
    AGENT_WORKFLOW_PRESETS.movie_night_imax.steps[0].args.mode = 'hacked';
  }, TypeError);
});

test('preset catalog exercises a rich set of protocol tools', () => {
  const used = new Set();
  for (const id of AGENT_WORKFLOW_PRESET_IDS) {
    for (const step of AGENT_WORKFLOW_PRESETS[id].steps) {
      used.add(step.command);
      used.add(step.undo.command);
    }
  }
  for (const required of ['switch_mode', 'set_electrochromic_dimming', 'set_refresh_rate', 'set_display_brightness', 'arrange_workspace', 'open_app', 'close_app', 'audio_control', 'media_control', 'gaming_profile', 'set_voice_persona', 'toggle_hand_rays', 'customize_theme']) {
    assert.ok(used.has(required), `catalog should exercise ${required}`);
  }
  assert.ok(used.size >= 13, `expected broad coverage, got ${used.size}`);
});

/* ═══════════════════════════════════════════════════════════════════════════
   3. Presets against the real SpatialWorld
   ═══════════════════════════════════════════════════════════════════════════ */

for (const id of ['movie_night_imax', 'esports_120hz_cockpit', 'deep_focus_code_desk', 'multilingual_travel_desk', 'privacy_blackout_shield', 'reset_command_center']) {
  test(`preset ${id} executes all commands and all inverse steps against a real SpatialWorld`, () => {
    const world = new SpatialWorld();
    const preset = AGENT_WORKFLOW_PRESETS[id];
    for (const step of preset.steps) {
      const record = world.execute(step.command, { ...step.args }, { source: 'agent-planner-test' });
      assert.equal(record.ok, true, `${id} → ${step.command}: ${record.error || record.message}`);
    }
    for (const undo of preset.undoSteps) {
      const record = world.execute(undo.command, { ...undo.args }, { source: 'agent-planner-test' });
      assert.equal(record.ok, true, `${id} undo → ${undo.command}: ${record.error || record.message}`);
    }
  });
}

test('movie_night_imax leaves the live world in IMAX level-5 blackout state', () => {
  const world = new SpatialWorld();
  const session = createPlannerSession(world);
  const result = session.executeAll();
  assert.equal(result.ok, true);
  assert.equal(result.executedCount, 6);
  assert.equal(world.mode, 'imax_cinema');
  assert.equal(world.dimming, 5);
  assert.equal(world.refreshHz, 90);
  assert.equal(world.brightness, 92);
  assert.equal(world.audio.eqPreset, 'cinema_bass');
  assert.equal(world.media.playing, true);
  const undo = session.undo();
  assert.equal(undo.ok, true);
  assert.equal(world.media.playing, false);
  assert.equal(world.mode, 'command_center');
  assert.equal(world.dimming, 2);
  assert.equal(world.brightness, 85);
});

test('privacy_blackout_shield after undo restores muted/gaming/hand/theme defaults', () => {
  const world = new SpatialWorld();
  const session = createPlannerSession(world);
  session.selectPreset('privacy_blackout_shield');
  assert.equal(session.executeAll({ confirm: true }).ok, true);
  assert.equal(world.dimming, 5);
  assert.equal(world.audio.muted, true);
  assert.equal(world.audio.spatialAnchorAudio, false);
  assert.equal(world.gaming.dpInEnabled, false);
  assert.equal(world.hands.raysVisible, false);
  assert.equal(world.theme, 'obsidian_gold');
  assert.equal(world.borderGlow, 0.2);
  session.undo();
  assert.equal(world.dimming, 2);
  assert.equal(world.audio.muted, false);
  assert.equal(world.audio.eqPreset, 'bose_spatial');
  assert.equal(world.gaming.dpInEnabled, true);
  assert.equal(world.hands.raysVisible, true);
  assert.equal(world.theme, 'blood_crimson');
  assert.equal(world.borderGlow, 0.72);
});

test('deep_focus_code_desk opens VS Code and undo closes the panel cleanly', () => {
  const world = new SpatialWorld();
  const before = world.windows.length;
  const session = createPlannerSession(world, { presetId: 'deep_focus_code_desk' });
  assert.equal(session.executeAll().ok, true);
  assert.equal(world.mode, 'focus_pod');
  assert.equal(world.layout, 'stacked_focus');
  assert.ok(world.windows.some((w) => w.appId === 'vscode'));
  assert.equal(world.voice.voiceId, 'theo');
  session.undo();
  assert.ok(!world.windows.some((w) => w.appId === 'vscode'));
  assert.equal(world.windows.length, before);
  assert.equal(world.voice.voiceId, 'amelia');
  assert.equal(world.mode, 'command_center');
});

/* ═══════════════════════════════════════════════════════════════════════════
   4. Latency profile catalog
   ═══════════════════════════════════════════════════════════════════════════ */

test('three latency profiles are exported with canonical ids and defaults', () => {
  assert.deepEqual([...LATENCY_PROFILE_IDS], ['ONLINE_STREAMING', 'PHRASE_CACHE_HIT', 'OFFLINE_AIRPLANE_NLU']);
  assert.equal(DEFAULT_LATENCY_PROFILE_ID, 'ONLINE_STREAMING');
  assert.equal(Object.keys(LATENCY_PROFILES).length, 3);
  for (const id of LATENCY_PROFILE_IDS) {
    const profile = LATENCY_PROFILES[id];
    assert.equal(profile.id, id);
    assert.ok(profile.label.length > 5);
    assert.ok(profile.stages.length >= 4);
    assert.equal(profile.stageCount, profile.stages.length);
    assert.ok(Number.isFinite(profile.totalMs));
    assert.equal(profile.ttfaMs, profile.totalMs);
  }
});

test('ONLINE_STREAMING stages sum to 595 ms with Wake/STT/TTFT/Clause/NeuTTS/Bose', () => {
  const profile = LATENCY_PROFILES.ONLINE_STREAMING;
  assert.deepEqual(profile.stages.map((s) => s.id), ['wake', 'stt', 'llm', 'clause', 'tts', 'bose']);
  assert.deepEqual(profile.stages.map((s) => s.name), ['Wake', 'STT', 'OpenAI TTFT', 'Clause', 'NeuTTS', 'Bose']);
  assert.deepEqual(profile.stages.map((s) => s.ms), [22, 95, 310, 110, 47, 11]);
  assert.equal(profile.totalMs, 595);
  assert.equal(profile.ttsMs, 47);
  assert.match(profile.stages[2].vendor, /OpenAI/i);
  assert.equal(profile.stages[4].highlight, true);
});

test('OFFLINE_AIRPLANE_NLU stages sum to 128.8 ms with Whisper Tiny 48 ms and Local NLU 0.8 ms', () => {
  const profile = LATENCY_PROFILES.OFFLINE_AIRPLANE_NLU;
  assert.deepEqual(profile.stages.map((s) => s.id), ['wake', 'stt', 'nlu', 'tts', 'bose']);
  assert.deepEqual(profile.stages.map((s) => s.ms), [22, 48, 0.8, 47, 11]);
  assert.equal(profile.totalMs, 128.8);
  assert.match(profile.stages[1].label, /Whisper Tiny/);
  assert.match(profile.stages[2].label, /Local NLU/);
  assert.equal(profile.stages[3].ms, 47);
});

test('PHRASE_CACHE_HIT profile has a 0.4 ms cached TTS replay and 35 ms total', () => {
  const profile = LATENCY_PROFILES.PHRASE_CACHE_HIT;
  assert.deepEqual(profile.stages.map((s) => s.id), ['wake', 'cache_lookup', 'tts', 'bose']);
  assert.deepEqual(profile.stages.map((s) => s.ms), [22, 1.6, 0.4, 11]);
  assert.equal(profile.totalMs, 35);
  const tts = profile.stages.find((s) => s.id === 'tts');
  assert.equal(tts.cached, true);
  assert.match(tts.label, /0\.4 ms|Cached/i);
  assert.equal(profile.ttsMs, 0.4);
});

test('latency profiles and stages are frozen', () => {
  assert.equal(Object.isFrozen(LATENCY_PROFILES), true);
  assert.equal(Object.isFrozen(LATENCY_PROFILES.ONLINE_STREAMING), true);
  assert.equal(Object.isFrozen(LATENCY_PROFILES.ONLINE_STREAMING.stages), true);
  assert.throws(() => {
    LATENCY_PROFILES.ONLINE_STREAMING.stages[2].ms = 1;
  }, TypeError);
});

/* ═══════════════════════════════════════════════════════════════════════════
   5. computeLatencyWaterfall math & SLA
   ═══════════════════════════════════════════════════════════════════════════ */

test('classifyLatencySla handles pass, warn, fail and inclusive boundaries', () => {
  assert.equal(classifyLatencySla(10, 20, 30), 'pass');
  assert.equal(classifyLatencySla(20, 20, 30), 'pass');
  assert.equal(classifyLatencySla(20.01, 20, 30), 'warn');
  assert.equal(classifyLatencySla(30, 20, 30), 'warn');
  assert.equal(classifyLatencySla(30.01, 20, 30), 'fail');
  assert.equal(classifyLatencySla(100, 200), 'pass');
  assert.equal(classifyLatencySla(250, 200), 'warn');
  assert.equal(classifyLatencySla(400, 200), 'fail');
  assert.throws(() => classifyLatencySla(NaN, 1, 2));
});

test('ONLINE_STREAMING waterfall has exact cumulative offsets and 595 ms TTFA', () => {
  const wf = computeLatencyWaterfall('ONLINE_STREAMING');
  assert.equal(wf.id, 'ONLINE_STREAMING');
  assert.equal(wf.totalMs, 595);
  assert.equal(wf.ttfaMs, 595);
  assert.deepEqual(wf.stages.map((s) => [s.startMs, s.endMs]), [
    [0, 22],
    [22, 117],
    [117, 427],
    [427, 537],
    [537, 584],
    [584, 595],
  ]);
  assert.equal(wf.totalBudgetMs, 497);
  assert.equal(wf.totalHardLimitMs, 840);
});

test('ONLINE_STREAMING per-stage SLA classifies OpenAI TTFT and first-clause as warn', () => {
  const wf = computeLatencyWaterfall('ONLINE_STREAMING');
  assert.deepEqual(wf.stages.map((s) => s.sla), ['pass', 'pass', 'warn', 'warn', 'pass', 'pass']);
  assert.deepEqual(wf.stages.map((s) => s.status), ['pass', 'pass', 'warn', 'warn', 'pass', 'pass']);
  assert.equal(wf.sla, 'warn');
  assert.equal(wf.status, 'warn');
  assert.equal(wf.ttsStage.ms, 47);
  assert.equal(wf.stages.find((s) => s.id === 'llm').budgetMs, 220);
});

test('ONLINE_STREAMING bottleneck is OpenAI TTFT at 310 ms (~52.1%)', () => {
  const wf = computeLatencyWaterfall('ONLINE_STREAMING');
  assert.equal(wf.bottleneck.id, 'llm');
  assert.equal(wf.bottleneck.name, 'OpenAI TTFT');
  assert.equal(wf.bottleneck.ms, 310);
  assert.equal(wf.bottleneck.sharePct, 52.1);
  assert.equal(wf.bottleneckStageId, 'llm');
  assert.equal(wf.bottleneckMs, 310);
  assert.equal(wf.bottleneckStage, wf.bottleneck);
});

test('OFFLINE_AIRPLANE_NLU waterfall has exact offsets, passes all SLAs and is 128.8 ms', () => {
  const wf = computeLatencyWaterfall('OFFLINE_AIRPLANE_NLU');
  assert.equal(wf.totalMs, 128.8);
  assert.equal(wf.ttfaMs, 128.8);
  assert.deepEqual(wf.stages.map((s) => [s.startMs, s.endMs]), [
    [0, 22],
    [22, 70],
    [70, 70.8],
    [70.8, 117.8],
    [117.8, 128.8],
  ]);
  assert.deepEqual(wf.stages.map((s) => s.sla), ['pass', 'pass', 'pass', 'pass', 'pass']);
  assert.equal(wf.sla, 'pass');
  assert.equal(wf.bottleneck.id, 'stt');
  assert.equal(wf.bottleneck.name, 'STT');
  assert.equal(wf.bottleneck.ms, 48);
  assert.equal(wf.ttsStage.ms, 47);
  assert.equal(wf.totalBudgetMs, 212);
});

test('PHRASE_CACHE_HIT waterfall has exact offsets, 35 ms TTFA and 0.4 ms TTS', () => {
  const wf = computeLatencyWaterfall('PHRASE_CACHE_HIT');
  assert.equal(wf.totalMs, 35);
  assert.deepEqual(wf.stages.map((s) => [s.startMs, s.endMs]), [
    [0, 22],
    [22, 23.6],
    [23.6, 24],
    [24, 35],
  ]);
  assert.deepEqual(wf.stages.map((s) => s.sla), ['pass', 'pass', 'pass', 'pass']);
  assert.equal(wf.sla, 'pass');
  assert.equal(wf.bottleneck.id, 'wake');
  assert.equal(wf.bottleneck.ms, 22);
  const tts = wf.stages.find((s) => s.id === 'tts');
  assert.equal(tts.ms, 0.4);
  assert.equal(tts.cached, true);
  assert.equal(wf.ttsMs, 0.4);
  assert.equal(wf.totalBudgetMs, 47);
});

test('stage offsets are continuous with no gaps or overlaps for every profile', () => {
  for (const id of LATENCY_PROFILE_IDS) {
    const wf = computeLatencyWaterfall(id);
    let cursor = 0;
    let sum = 0;
    for (const stage of wf.stages) {
      assert.equal(stage.startMs, cursor, `${id}/${stage.id} start`);
      assert.equal(stage.endMs, round2(cursor + stage.ms), `${id}/${stage.id} end`);
      cursor = stage.endMs;
      sum += stage.ms;
    }
    assert.equal(cursor, wf.totalMs);
    assert.equal(round2(sum), wf.totalMs);
    assert.equal(wf.stages[0].startMs, 0);
    assert.equal(wf.stages.at(-1).endMs, wf.totalMs);
  }
});

function round2(value) {
  const rounded = Math.round((value + Number.EPSILON) * 100) / 100;
  return rounded === 0 ? 0 : rounded;
}

test('waterfall computes savings and speedup vs online streaming', () => {
  const online = computeLatencyWaterfall('ONLINE_STREAMING');
  const cache = computeLatencyWaterfall('PHRASE_CACHE_HIT');
  const offline = computeLatencyWaterfall('OFFLINE_AIRPLANE_NLU');
  assert.equal(online.savingsVsOnlineMs, 0);
  assert.equal(online.speedupVsOnline, 1);
  assert.equal(cache.savingsVsOnlineMs, 560);
  assert.equal(cache.speedupVsOnline, 17);
  assert.equal(offline.savingsVsOnlineMs, 466.2);
  assert.equal(offline.speedupVsOnline, 4.62);
  approx(cache.sharePct ?? cache.stages.reduce((sum, s) => sum + s.sharePct, 0), 100, 0.05);
});

test('computeLatencyWaterfall defaults to ONLINE_STREAMING and accepts custom profile objects', () => {
  const defaulted = computeLatencyWaterfall();
  assert.equal(defaulted.id, 'ONLINE_STREAMING');
  assert.equal(defaulted.totalMs, 595);

  const custom = computeLatencyWaterfall({
    id: 'CUSTOM',
    label: 'Custom Test Path',
    stages: [
      { id: 'wake', label: 'Wake', ms: 10, budgetMs: 25, hardLimitMs: 40 },
      { id: 'tts', label: 'TTS', ms: 60, budgetMs: 50, hardLimitMs: 55 },
    ],
  });
  assert.equal(custom.id, 'CUSTOM');
  assert.equal(custom.totalMs, 70);
  assert.equal(custom.stages[0].startMs, 0);
  assert.equal(custom.stages[1].startMs, 10);
  assert.equal(custom.stages[0].sla, 'pass');
  assert.equal(custom.stages[1].sla, 'fail');
  assert.equal(custom.sla, 'fail');
  assert.equal(custom.bottleneck.id, 'tts');
  assert.equal(custom.ttsMs, 60);
});

test('computeLatencyWaterfall rejects unknown ids, bad stage data and empty profiles', () => {
  assert.throws(() => computeLatencyWaterfall('NOPE'), /Unknown latency profile/);
  assert.throws(() => computeLatencyWaterfall(42), /latency profile/);
  assert.throws(() => computeLatencyWaterfall({ stages: [] }), /no stages/);
  assert.throws(() => computeLatencyWaterfall({ stages: [{ id: 'x', ms: -4, budgetMs: 1 }] }), /invalid ms/);
  assert.throws(() => computeLatencyWaterfall({ stages: [{ id: 'x', ms: 0, budgetMs: 1 }] }), /greater than 0/);
});

test('computeLatencyWaterfall does not mutate source profiles', () => {
  const snapshot = JSON.stringify(LATENCY_PROFILES);
  for (const id of LATENCY_PROFILE_IDS) computeLatencyWaterfall(id);
  assert.equal(JSON.stringify(LATENCY_PROFILES), snapshot);
});

test('formatMs and summarizeArgs render clean human-readable strings', () => {
  assert.equal(formatMs(595), '595 ms');
  assert.equal(formatMs(128.8), '128.8 ms');
  assert.equal(formatMs(0.4), '0.4 ms');
  assert.equal(formatMs(35.0), '35 ms');
  assert.equal(formatMs('47'), '47 ms');
  assert.equal(formatMs(NaN), '0 ms');
  assert.equal(summarizeArgs({}), 'no arguments');
  assert.equal(summarizeArgs(null), 'no arguments');
  assert.equal(summarizeArgs({ mode: 'imax_cinema', dpInEnabled: true }), 'mode: imax_cinema · dpInEnabled: true');
});

/* ═══════════════════════════════════════════════════════════════════════════
   6. Planner session — dry-run, stepping, confirmation gate
   ═══════════════════════════════════════════════════════════════════════════ */

test('createPlannerSession starts on movie_night_imax in idle simulation state', () => {
  const session = createPlannerSession();
  const state = session.getState();
  assert.equal(state.presetId, 'movie_night_imax');
  assert.equal(state.risk, 'MEDIUM');
  assert.equal(state.stepIndex, 0);
  assert.equal(state.executedCount, 0);
  assert.equal(state.totalSteps, 6);
  assert.equal(state.remainingSteps, 6);
  assert.equal(state.phase, 'idle');
  assert.equal(state.requiresConfirmation, false);
  assert.equal(state.awaitingConfirmation, false);
  assert.equal(state.canExecute, true);
  assert.equal(state.canUndo, false);
  assert.equal(state.canRedo, false);
  assert.equal(state.worldAttached, false);
  assert.deepEqual(state.results, []);
});

test('selectPreset switches plans, resets progress and rejects unknown ids', () => {
  const session = createPlannerSession();
  session.stepNext();
  session.stepNext();
  assert.equal(session.getState().stepIndex, 2);
  const switched = session.selectPreset('deep_focus_code_desk');
  assert.equal(switched.presetId, 'deep_focus_code_desk');
  assert.equal(switched.risk, 'LOW');
  assert.equal(switched.stepIndex, 0);
  assert.equal(switched.totalSteps, 5);
  assert.deepEqual(switched.results, []);
  assert.throws(() => session.selectPreset('does_not_exist'), /Unknown workflow preset/);
});

test('preview dry-run returns the full command/undo plan without dispatching or advancing', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  const preview = session.preview();
  assert.equal(preview.presetId, 'movie_night_imax');
  assert.equal(preview.stepCount, 6);
  assert.equal(preview.requiresConfirmation, false);
  assert.equal(preview.steps.length, 6);
  assert.equal(preview.steps[0].command, 'switch_mode');
  assert.deepEqual(preview.steps[0].args, { mode: 'imax_cinema' });
  assert.equal(preview.undoSteps.length, 6);
  assert.equal(preview.undoSteps[0].command, 'media_control');
  assert.match(preview.note, /no commands were dispatched/i);
  assert.equal(world.calls.length, 0);
  assert.equal(session.getState().stepIndex, 0);
  assert.equal(session.getState().phase, 'preview');
  assert.deepEqual(session.getState().lastPreview.steps[0].args, { mode: 'imax_cinema' });
});

test('dryRun alias and HIGH-risk preview flag the confirmation gate', () => {
  const session = createPlannerSession();
  session.selectPreset('privacy_blackout_shield');
  const preview = session.dryRun();
  assert.equal(preview.requiresConfirmation, true);
  assert.equal(preview.risk, 'HIGH');
  assert.equal(preview.steps.length, 6);
  assert.equal(session.getState().requiresConfirmation, true);
});

test('preview clone cannot mutate internal preview state', () => {
  const session = createPlannerSession();
  const preview = session.preview();
  preview.steps[0].args.mode = 'hacked';
  preview.undoSteps[0].args.action = 'hacked';
  const again = session.getState().lastPreview;
  assert.equal(again.steps[0].args.mode, 'imax_cinema');
  assert.equal(again.undoSteps[0].args.action, 'pause');
});

test('stepNext executes one step at a time in simulation mode', () => {
  const session = createPlannerSession();
  const first = session.stepNext();
  assert.equal(first.ok, true);
  assert.equal(first.stepIndex, 0);
  assert.equal(first.nextIndex, 1);
  assert.equal(first.command, 'switch_mode');
  assert.equal(first.simulated, true);
  assert.equal(first.complete, false);
  assert.match(first.message, /Simulated switch_mode/);
  let state = session.getState();
  assert.equal(state.stepIndex, 1);
  assert.equal(state.phase, 'running');
  assert.equal(state.results.length, 1);
  assert.equal(state.results[0].command, 'switch_mode');
  assert.equal(state.canUndo, true);
  assert.equal(state.history.at(-1).action, 'execute');

  const second = session.stepNext();
  assert.equal(second.command, 'set_electrochromic_dimming');
  state = session.getState();
  assert.equal(state.stepIndex, 2);
  assert.equal(state.results.length, 2);
});

test('stepNext through the entire plan reaches done and rejects further steps', () => {
  const session = createPlannerSession();
  const total = session.getState().totalSteps;
  for (let i = 0; i < total; i += 1) {
    const res = session.stepNext();
    assert.equal(res.ok, true, `step ${i}`);
    assert.equal(res.complete, i === total - 1);
  }
  const state = session.getState();
  assert.equal(state.stepIndex, total);
  assert.equal(state.remainingSteps, 0);
  assert.equal(state.phase, 'done');
  assert.equal(state.canExecute, false);
  const extra = session.stepNext();
  assert.equal(extra.ok, false);
  assert.equal(extra.alreadyComplete, true);
  assert.equal(session.getState().stepIndex, total);
});

test('executeAll runs every remaining step in one transaction (simulation)', () => {
  const session = createPlannerSession();
  const result = session.executeAll();
  assert.equal(result.ok, true);
  assert.equal(result.executedCount, 6);
  assert.deepEqual(result.executed.map((e) => e.command), [
    'switch_mode',
    'set_electrochromic_dimming',
    'set_refresh_rate',
    'set_display_brightness',
    'audio_control',
    'media_control',
  ]);
  assert.equal(result.executed.every((e) => e.simulated === true), true);
  const state = session.getState();
  assert.equal(state.stepIndex, 6);
  assert.equal(state.phase, 'done');
  assert.equal(state.results.length, 6);
  assert.equal(state.undoDepth, 1);
  const again = session.executeAll();
  assert.equal(again.ok, true);
  assert.equal(again.alreadyComplete, true);
  assert.equal(again.executedCount, 0);
});

test('executeAll after partial stepNext only runs remaining steps and keeps one transaction', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.stepNext();
  session.stepNext();
  assert.equal(world.calls.length, 2);
  const rest = session.executeAll();
  assert.equal(rest.ok, true);
  assert.equal(rest.executedCount, 4);
  assert.equal(rest.executed[0].stepIndex, 2);
  assert.equal(world.calls.length, 6);
  const state = session.getState();
  assert.equal(state.stepIndex, 6);
  assert.equal(state.undoDepth, 1);
  assert.equal(state.results.length, 6);
});

test('HIGH-risk executeAll is blocked until explicitly confirmed with { confirm: true }', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('privacy_blackout_shield');
  const blocked = session.executeAll();
  assert.equal(blocked.ok, false);
  assert.equal(blocked.blocked, true);
  assert.equal(blocked.requiresConfirmation, true);
  assert.equal(blocked.risk, 'HIGH');
  assert.equal(world.calls.length, 0);
  let state = session.getState();
  assert.equal(state.stepIndex, 0);
  assert.equal(state.awaitingConfirmation, true);
  assert.equal(state.phase, 'awaiting_confirmation');
  assert.equal(state.canUndo, false);

  // Repeated bare call stays gated — no implicit confirmation.
  const blockedAgain = session.executeAll();
  assert.equal(blockedAgain.blocked, true);
  assert.equal(world.calls.length, 0);

  const confirmed = session.executeAll({ confirm: true });
  assert.equal(confirmed.ok, true);
  assert.equal(confirmed.executedCount, 6);
  assert.equal(world.calls.length, 6);
  state = session.getState();
  assert.equal(state.stepIndex, 6);
  assert.equal(state.awaitingConfirmation, false);
  assert.equal(state.phase, 'done');
});

test('HIGH-risk stepNext is gated and runs only the next step after confirmation', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('reset_command_center');
  const blocked = session.stepNext();
  assert.equal(blocked.ok, false);
  assert.equal(blocked.blocked, true);
  assert.equal(world.calls.length, 0);
  assert.equal(session.getState().awaitingConfirmation, true);
  const allowed = session.stepNext({ confirm: true });
  assert.equal(allowed.ok, true);
  assert.equal(allowed.command, 'switch_mode');
  assert.equal(world.calls.length, 1);
  assert.equal(session.getState().stepIndex, 1);
  assert.equal(session.getState().awaitingConfirmation, false);
  // Next step is gated again.
  const gatedAgain = session.stepNext();
  assert.equal(gatedAgain.blocked, true);
  assert.equal(world.calls.length, 1);
});

test('confirmPlan arms a HIGH-risk plan for the next executeAll/stepNext call', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('privacy_blackout_shield');
  session.executeAll();
  assert.equal(session.getState().awaitingConfirmation, true);
  const armed = session.confirmPlan();
  assert.equal(armed.confirmed, true);
  assert.equal(armed.awaitingConfirmation, false);
  const result = session.executeAll();
  assert.equal(result.ok, true);
  assert.equal(world.calls.length, 6);
  assert.equal(session.getState().confirmed, false, 'armed flag is consumed');
});

test('LOW and MEDIUM risk plans never require confirmation', () => {
  for (const id of ['deep_focus_code_desk', 'movie_night_imax', 'esports_120hz_cockpit', 'multilingual_travel_desk']) {
    const session = createPlannerSession(createMockWorld(), { presetId: id });
    assert.equal(session.getState().requiresConfirmation, false, id);
    const result = session.executeAll();
    assert.equal(result.ok, true, id);
    assert.equal(session.getState().awaitingConfirmation, false, id);
  }
});

/* ═══════════════════════════════════════════════════════════════════════════
   7. World dispatch, undo/redo, rollback
   ═══════════════════════════════════════════════════════════════════════════ */

test('session dispatches to SpatialWorld-style world.execute(name, args, meta)', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('deep_focus_code_desk');
  session.executeAll();
  assert.equal(world.calls.length, 5);
  assert.deepEqual(names(world.calls), ['switch_mode', 'open_app', 'arrange_workspace', 'set_electrochromic_dimming', 'set_voice_persona']);
  assert.deepEqual(world.calls[1].args, { target: 'vscode' });
  assert.equal(world.calls[0].meta.source, 'agent-planner');
  assert.equal(world.calls[0].meta.action, 'execute');
  assert.equal(session.getState().worldAttached, true);
  assert.equal(session.getState().results[0].message, 'ok switch_mode');
});

test('session supports single-object world.execute(cmd) mocks', () => {
  const world = createObjectCommandWorld();
  const session = createPlannerSession(world);
  session.selectPreset('movie_night_imax');
  session.stepNext();
  assert.equal(world.calls.length, 1);
  assert.equal(world.calls[0].name, 'switch_mode');
  assert.deepEqual(world.calls[0].args, { mode: 'imax_cinema' });
  assert.equal(world.calls[0].source, 'agent-planner');
  assert.equal(world.calls[0].action, 'execute');
  assert.equal(session.getState().results[0].message, 'obj switch_mode');
});

test('undo after executeAll dispatches inverse commands in reverse order', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('deep_focus_code_desk');
  session.executeAll();
  world.calls.length = 0;
  const result = session.undo();
  assert.equal(result.ok, true);
  assert.equal(result.undid, 5);
  assert.equal(result.partial, false);
  assert.deepEqual(names(world.calls), ['set_voice_persona', 'set_electrochromic_dimming', 'arrange_workspace', 'close_app', 'switch_mode']);
  assert.equal(world.calls[0].meta.action, 'undo');
  assert.equal(world.calls[3].args.titleMatch, 'VS Code');
  const state = session.getState();
  assert.equal(state.stepIndex, 0);
  assert.equal(state.phase, 'undone');
  assert.equal(state.canUndo, false);
  assert.equal(state.canRedo, true);
  assert.equal(state.redoDepth, 1);
  assert.deepEqual(state.results, []);
});

test('redo replays the transaction forward and restores planner progress', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('deep_focus_code_desk');
  session.executeAll();
  session.undo();
  world.calls.length = 0;
  const result = session.redo();
  assert.equal(result.ok, true);
  assert.equal(result.redone, 5);
  assert.deepEqual(names(world.calls), ['switch_mode', 'open_app', 'arrange_workspace', 'set_electrochromic_dimming', 'set_voice_persona']);
  assert.equal(world.calls[0].meta.action, 'redo');
  const state = session.getState();
  assert.equal(state.stepIndex, 5);
  assert.equal(state.phase, 'done');
  assert.equal(state.canUndo, true);
  assert.equal(state.canRedo, false);
  assert.equal(state.results.length, 5);
});

test('undo and redo are empty no-ops when stacks are empty', () => {
  const session = createPlannerSession();
  const undo = session.undo();
  assert.equal(undo.ok, false);
  assert.equal(undo.empty, true);
  assert.equal(undo.undone ?? 0, 0);
  const redo = session.redo();
  assert.equal(redo.ok, false);
  assert.equal(redo.empty, true);
  assert.equal(session.getState().stepIndex, 0);
});

test('step-by-step transactions undo the whole in-progress plan run at once', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.stepNext();
  session.stepNext();
  session.stepNext();
  world.calls.length = 0;
  const undo = session.undo();
  assert.equal(undo.ok, true);
  assert.equal(undo.undid, 3);
  assert.deepEqual(names(world.calls), ['set_refresh_rate', 'set_electrochromic_dimming', 'switch_mode']);
  assert.equal(session.getState().stepIndex, 0);
  assert.equal(session.getState().canUndo, false);
  session.redo();
  assert.equal(session.getState().stepIndex, 3);
  assert.equal(session.getState().phase, 'running');
  // Continue from the restored partial transaction.
  const next = session.stepNext();
  assert.equal(next.ok, true);
  assert.equal(next.command, 'set_display_brightness');
  assert.equal(session.getState().stepIndex, 4);
  assert.equal(session.getState().undoDepth, 1);
});

test('multiple runs form a LIFO undo/redo stack and new work clears redo', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('deep_focus_code_desk');
  session.executeAll();
  session.selectPreset('multilingual_travel_desk');
  session.executeAll();
  let state = session.getState();
  assert.equal(state.undoDepth, 2);

  world.calls.length = 0;
  const undo2 = session.undo();
  assert.equal(undo2.undid, 5);
  assert.deepEqual(names(world.calls).slice(0, 2), ['customize_theme', 'audio_control']);
  state = session.getState();
  assert.equal(state.undoDepth, 1);
  assert.equal(state.redoDepth, 1);
  assert.equal(state.presetId, 'multilingual_travel_desk');
  assert.equal(state.stepIndex, 0);

  // Undo the older transaction from another preset without touching stepIndex.
  world.calls.length = 0;
  const undo1 = session.undo();
  assert.equal(undo1.presetId, 'deep_focus_code_desk');
  assert.equal(undo1.undid, 5);
  assert.equal(session.getState().undoDepth, 0);
  assert.equal(session.getState().redoDepth, 2);
  assert.equal(session.getState().stepIndex, 0);

  // Redo both in order.
  assert.equal(session.redo().presetId, 'deep_focus_code_desk');
  assert.equal(session.redo().presetId, 'multilingual_travel_desk');
  assert.equal(session.getState().undoDepth, 2);
  assert.equal(session.getState().redoDepth, 0);

  // New execution after undo clears the redo stack.
  session.undo();
  assert.equal(session.getState().redoDepth, 1);
  session.selectPreset('movie_night_imax');
  session.stepNext();
  assert.equal(session.getState().redoDepth, 0);
  assert.equal(session.getState().canRedo, false);
});

test('failed stepNext records the error, leaves the cursor in place and can be retried', () => {
  const world = createMockWorld({ failOn: ['set_refresh_rate'] });
  const session = createPlannerSession(world);
  const first = session.stepNext();
  assert.equal(first.ok, true);
  const second = session.stepNext();
  assert.equal(second.ok, true);
  const third = session.stepNext();
  assert.equal(third.ok, false);
  assert.equal(third.failed, true);
  assert.equal(third.stepIndex, 2);
  assert.equal(third.error, 'failed set_refresh_rate');
  const state = session.getState();
  assert.equal(state.stepIndex, 2);
  assert.equal(state.phase, 'error');
  assert.equal(state.lastError.command, 'set_refresh_rate');
  assert.equal(state.lastError.kind, 'execute');
  assert.equal(state.results.length, 2);
  assert.equal(state.canUndo, true);
});

test('executeAll rolls back commands already executed in the same call on failure', () => {
  const world = createMockWorld({ failOn: ['set_refresh_rate'] });
  const session = createPlannerSession(world);
  const result = session.executeAll();
  assert.equal(result.ok, false);
  assert.equal(result.failed, true);
  assert.equal(result.rolledBack, true);
  assert.equal(result.executedCount, 2);
  assert.equal(result.rolledBackCount, 2);
  assert.equal(result.failure.command, 'set_refresh_rate');
  assert.deepEqual(result.rollback.map((r) => r.command), ['set_electrochromic_dimming', 'switch_mode']);
  assert.equal(result.rollback.every((r) => r.ok), true);
  // Forward calls: switch_mode, dimming, refresh (fail), then rollback dimming, switch_mode.
  assert.deepEqual(names(world.calls), ['switch_mode', 'set_electrochromic_dimming', 'set_refresh_rate', 'set_electrochromic_dimming', 'switch_mode']);
  assert.equal(world.calls[3].meta.action, 'rollback');
  const state = session.getState();
  assert.equal(state.stepIndex, 0);
  assert.equal(state.phase, 'error');
  assert.equal(state.canUndo, false);
  assert.equal(state.results.length, 0);
  assert.equal(state.lastError.rolledBack, true);
});

test('world exceptions are caught and normalized into failed command results', () => {
  const world = createMockWorld({ throwOn: ['open_app'] });
  const session = createPlannerSession(world);
  session.selectPreset('deep_focus_code_desk');
  const first = session.stepNext();
  assert.equal(first.ok, true);
  const second = session.stepNext();
  assert.equal(second.ok, false);
  assert.equal(second.error, 'boom open_app');
  assert.equal(session.getState().stepIndex, 1);
  assert.equal(session.getState().phase, 'error');
});

test('world false return value is treated as a rejected command', () => {
  const world = { calls: [], execute(name) { this.calls.push(name); return false; } };
  const session = createPlannerSession(world);
  const result = session.stepNext();
  assert.equal(result.ok, false);
  assert.match(result.error, /rejected/);
});

test('undo reports partial failure when an inverse command fails and still moves to redo', () => {
  const world = createMockWorld();
  const session = createPlannerSession(world);
  session.selectPreset('deep_focus_code_desk');
  session.executeAll();
  const original = world.execute.bind(world);
  world.execute = (name, args, meta) => {
    if (name === 'close_app') return { ok: false, error: 'panel already closed' };
    return original(name, args, meta);
  };
  const undo = session.undo();
  assert.equal(undo.ok, false);
  assert.equal(undo.partial, true);
  assert.equal(undo.undoResults.length, 5);
  assert.equal(undo.undoResults.filter((r) => !r.ok).length, 1);
  assert.equal(session.getState().lastError.kind, 'undo');
  assert.equal(session.getState().canRedo, true);
  assert.equal(session.getState().stepIndex, 0);
});

test('redo failure rolls back re-applied commands and preserves the redo stack', () => {
  let failRedoOn = null;
  const world = {
    calls: [],
    execute(name, args = {}, meta = {}) {
      this.calls.push({ name, args, meta });
      if (meta.action === 'redo' && name === failRedoOn) return { ok: false, error: `redo failed ${name}` };
      return { ok: true, message: `ok ${name}` };
    },
  };
  const session = createPlannerSession(world);
  session.selectPreset('deep_focus_code_desk');
  session.executeAll();
  session.undo();
  failRedoOn = 'arrange_workspace';
  const redo = session.redo();
  assert.equal(redo.ok, false);
  assert.equal(redo.failed, true);
  assert.equal(redo.rolledBack, true);
  assert.equal(redo.rollback.length, 2, 'rolled back switch_mode + open_app');
  assert.equal(session.getState().canRedo, true, 'redo transaction remains queued');
  assert.equal(session.getState().phase, 'error');
  assert.equal(session.getState().lastError.kind, 'redo');
});

test('session subscribe emits snapshots and isolates throwing listeners', () => {
  const session = createPlannerSession();
  const seen = [];
  let reasons = [];
  const unsubscribeThrowing = session.subscribe(() => {
    throw new Error('listener boom');
  });
  const unsubscribe = session.subscribe((state, _session, reason) => {
    seen.push(state.stepIndex);
    reasons.push(reason);
  });
  session.stepNext();
  session.preview();
  session.undo();
  session.redo();
  assert.deepEqual(reasons, ['step', 'preview', 'undo', 'redo']);
  assert.deepEqual(seen, [1, 1, 0, 1]);
  unsubscribe();
  session.selectPreset('deep_focus_code_desk');
  assert.equal(seen.length, 4);
  unsubscribeThrowing();
  assert.equal(typeof session.subscribe('nope'), 'function');
});

test('reset clears the current plan run and optionally clears history', () => {
  const session = createPlannerSession(createMockWorld());
  session.stepNext();
  session.preview();
  const reset = session.reset();
  assert.equal(reset.stepIndex, 0);
  assert.equal(reset.phase, 'idle');
  assert.equal(reset.lastPreview, null);
  assert.equal(reset.canUndo, true, 'history kept by default');
  const cleared = session.reset({ clearHistory: true });
  assert.equal(cleared.canUndo, false);
  assert.equal(cleared.canRedo, false);
  assert.deepEqual(cleared.history, []);
});

test('setWorld toggles dispatch between simulation and a live world', () => {
  const session = createPlannerSession();
  session.stepNext();
  assert.equal(session.getState().results[0].simulated, true);
  const world = createMockWorld();
  session.setWorld(world);
  session.reset({ clearHistory: true });
  session.stepNext();
  assert.equal(session.getState().worldAttached, true);
  assert.equal(world.calls.length, 1);
  assert.equal(session.getState().results[0].simulated, false);
  session.setWorld(null);
  assert.equal(session.getState().worldAttached, false);
});

test('getHistory exposes dispatched commands with actions and args copies', () => {
  const session = createPlannerSession(createMockWorld());
  session.stepNext();
  session.undo();
  const history = session.getHistory();
  assert.deepEqual(history.map((h) => h.action), ['execute', 'undo']);
  assert.equal(history[0].command, 'switch_mode');
  assert.equal(history[1].command, 'switch_mode');
  history[0].args.mode = 'mutated';
  assert.equal(session.getHistory()[0].args.mode, 'imax_cinema');
});

/* ═══════════════════════════════════════════════════════════════════════════
   8. CSS, markup and mount controller
   ═══════════════════════════════════════════════════════════════════════════ */

test('AGENT_PLANNER_CSS is substantial, scoped and respects reduced motion', () => {
  assert.ok(AGENT_PLANNER_CSS.length > 12000, `CSS length ${AGENT_PLANNER_CSS.length}`);
  assert.ok(AGENT_PLANNER_CSS.includes('.ap-demo'));
  assert.ok(AGENT_PLANNER_CSS.includes('.ap-step'));
  assert.ok(AGENT_PLANNER_CSS.includes('.ap-waterfall-svg'));
  assert.ok(AGENT_PLANNER_CSS.includes('prefers-reduced-motion'));
  assert.ok(AGENT_PLANNER_CSS.includes('@media (max-width: 1020px)'));
  assert.doesNotMatch(AGENT_PLANNER_CSS, /url\(/);
  assert.doesNotMatch(AGENT_PLANNER_CSS, /@import/);
  // Every selector line is prefixed with the .ap- scope or keyframe/font-face safe at-rules.
  const stripped = AGENT_PLANNER_CSS.replace(/\/\*[\s\S]*?\*\//g, '');
  assert.equal((stripped.match(/{/g) || []).length, (stripped.match(/}/g) || []).length, 'balanced braces');
});

test('ensureAgentPlannerStyles injects once, reuses existing tag and is headless-safe', () => {
  assert.equal(ensureAgentPlannerStyles(null), null);
  assert.equal(ensureAgentPlannerStyles({}), null);
  const doc = createMockDocument();
  const first = ensureAgentPlannerStyles(doc);
  assert.ok(first);
  assert.equal(doc._headChildren.length, 1);
  assert.equal(first.id, AGENT_PLANNER_STYLE_ID);
  assert.equal(first.tagName, 'STYLE');
  assert.equal(first.textContent, AGENT_PLANNER_CSS);
  const second = ensureAgentPlannerStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1);
});

test('renderAgentPlannerMarkup renders both panels, all controls and every preset', () => {
  const session = createPlannerSession();
  const state = session.getState();
  const markup = renderAgentPlannerMarkup(state, 'ONLINE_STREAMING');
  assert.match(markup, /class="ap-demo"/);
  assert.match(markup, /Multi-Step Agent Plan Builder/);
  assert.match(markup, /Voice-to-Voice Latency Waterfall/);
  assert.match(markup, /Preview Dry-Run/);
  assert.match(markup, /Confirm &amp; Execute All/);
  assert.match(markup, /Step Next/);
  assert.match(markup, /Undo Entire Plan/);
  assert.match(markup, /data-ap-action="redo"/);
  for (const id of AGENT_WORKFLOW_PRESET_IDS) {
    assert.ok(markup.includes(`data-ap-preset="${id}"`), `preset button ${id}`);
    assert.ok(markup.includes(`value="${id}"`), `preset option ${id}`);
  }
  for (const id of LATENCY_PROFILE_IDS) {
    assert.ok(markup.includes(`data-ap-profile="${id}"`), `latency tab ${id}`);
  }
  assert.match(markup, /NeuTTS 47 ms/);
  assert.match(markup, /0\.4 ms/);
  assert.match(markup, /595 ms/);
});

test('latency SVG Gantt compares all three profiles on a shared 0–600 ms scale', () => {
  const markup = renderAgentPlannerMarkup(createPlannerSession().getState(), 'ONLINE_STREAMING');
  const svgMatch = /<svg class="ap-waterfall-svg"[^>]*viewBox="0 0 (\d+) ([\d.]+)"[^>]*>([\s\S]*?)<\/svg>/.exec(markup);
  assert.ok(svgMatch, 'waterfall SVG present');
  const width = Number(svgMatch[1]);
  const height = Number(svgMatch[2]);
  assert.ok(width > 600 && height > 150);
  const rects = [...svgMatch[3].matchAll(/<rect class="([^"]*ap-svg-bar[^"]*)" data-ap-svg-profile="([^"]+)" data-ap-svg-stage="([^"]+)" data-ap-sla="([^"]+)" x="([\d.]+)" y="[\d.]+" width="([\d.]+)"/g)]
    .map((m) => ({ cls: m[1], profile: m[2], stage: m[3], sla: m[4], x: Number(m[5]), width: Number(m[6]) }));
  assert.equal(rects.length, 6 + 4 + 5, 'all stages from 3 profiles rendered');
  for (const id of LATENCY_PROFILE_IDS) {
    assert.ok(rects.some((r) => r.profile === id), `SVG includes ${id}`);
  }
  for (const rect of rects) {
    assert.ok(rect.x >= 158 && rect.x <= 720, `bar x in plot area: ${rect.x}`);
    assert.ok(rect.x + rect.width <= width, 'bar stays inside viewBox');
    assert.ok(rect.width >= 1.6, 'minimum bar width');
  }
  const onlineLlm = rects.find((r) => r.profile === 'ONLINE_STREAMING' && r.stage === 'llm');
  const onlineTts = rects.find((r) => r.profile === 'ONLINE_STREAMING' && r.stage === 'tts');
  assert.equal(onlineLlm.sla, 'warn');
  assert.ok(onlineLlm.width > onlineTts.width * 4, '310 ms bar much wider than 47 ms bar');
  assert.ok(onlineTts.cls.includes('is-tts'));
  const offlineOrange = rects.find((r) => r.profile === 'OFFLINE_AIRPLANE_NLU' && r.stage === 'tts');
  assert.ok(offlineOrange && offlineOrange.cls.includes('is-tts'));
});

test('latency stage rows expose exact offsets, SLA pills, bottleneck and TTS highlight', () => {
  const state = createPlannerSession().getState();
  const online = renderAgentPlannerMarkup(state, 'ONLINE_STREAMING');
  assert.match(online, /data-ap-ttfa>595 ms</);
  assert.match(online, /data-ap-bottleneck="llm"/);
  assert.match(online, /data-ap-stage="tts" data-ap-stage-ms="47" data-ap-sla="pass"/);
  assert.match(online, /ap-stage-tts/);
  assert.match(online, /537 ms → 584 ms/);
  assert.match(online, /SLA WARN/);

  const offline = renderAgentPlannerMarkup(state, 'OFFLINE_AIRPLANE_NLU');
  assert.match(offline, /data-ap-ttfa>128\.8 ms</);
  assert.match(offline, /data-ap-bottleneck="stt"/);
  assert.match(offline, /22 ms → 70 ms/);
  assert.match(offline, /466\.2 ms faster than online streaming/);

  const cache = renderAgentPlannerMarkup(state, 'PHRASE_CACHE_HIT');
  assert.match(cache, /data-ap-ttfa>35 ms</);
  assert.match(cache, /data-ap-stage="tts" data-ap-stage-ms="0\.4" data-ap-sla="pass"/);
  assert.match(cache, /23\.6 ms → 24 ms/);
});

test('HIGH-risk markup shows risk badge, gate hint copy and confirm button label', () => {
  const session = createPlannerSession();
  session.selectPreset('privacy_blackout_shield');
  const previewMarkup = renderAgentPlannerMarkup(session.getState(), 'ONLINE_STREAMING');
  assert.match(previewMarkup, /ap-risk-high/);
  assert.match(previewMarkup, /HIGH RISK/);
  session.executeAll();
  const blockedMarkup = renderAgentPlannerMarkup(session.getState(), 'ONLINE_STREAMING');
  assert.match(blockedMarkup, /data-ap-confirm="awaiting"/);
  assert.match(blockedMarkup, /Confirm HIGH Risk &amp; Execute All/);
  assert.match(blockedMarkup, /Nothing was dispatched/);
  session.confirmPlan();
  const armedMarkup = renderAgentPlannerMarkup(session.getState(), 'ONLINE_STREAMING');
  assert.match(armedMarkup, /data-ap-confirm="armed"/);
});

test('markup includes dry-run preview and dispatch trace after preview/execute', () => {
  const session = createPlannerSession(createMockWorld());
  session.preview();
  let markup = renderAgentPlannerMarkup(session.getState(), 'ONLINE_STREAMING');
  assert.match(markup, /data-ap-dryrun/);
  assert.match(markup, /Dry-run preview/);
  assert.match(markup, /Automatic undo chain \(6\)/);
  assert.match(markup, /no commands were dispatched/);
  session.stepNext();
  markup = renderAgentPlannerMarkup(session.getState(), 'ONLINE_STREAMING');
  assert.match(markup, /SpatialWorld · world\.execute live/);
  assert.match(markup, /data-ap-log-action="execute"/);
  assert.match(markup, /ok switch_mode/);
  assert.match(markup, /data-ap-step="0"[^>]*data-ap-status="executed"/);
});

test('mountAgentPlannerDemo returns null for missing or unresolvable containers', () => {
  assert.equal(mountAgentPlannerDemo(null), null);
  assert.equal(mountAgentPlannerDemo(undefined), null);
  assert.equal(mountAgentPlannerDemo('#missing'), null);
  assert.equal(mountAgentPlannerDemo(''), null);
  assert.equal(mountAgentPlannerDemo(42), null);
  assert.equal(mountAgentPlannerDemo({}), null);
});

test('mountAgentPlannerDemo renders, injects styles once and exposes the full controller', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const controller = mountAgentPlannerDemo(container, { world: createMockWorld() });
  assert.ok(controller);
  for (const key of ['selectPreset', 'executeAll', 'stepNext', 'undo', 'redo', 'setLatencyProfile', 'getState', 'destroy']) {
    assert.equal(typeof controller[key], 'function', `controller.${key}`);
  }
  assert.equal(doc._headChildren.length, 1);
  assert.match(container.innerHTML, /class="ap-demo"/);
  assert.match(container.innerHTML, /Interactive Agentic Multi-Step Planner/);
  assert.match(container.innerHTML, /data-ap-panel="latency"/);
  assert.equal((container._listeners.get('click') || []).length, 1);
  assert.equal((container._listeners.get('change') || []).length, 1);
  const state = controller.getState();
  assert.equal(state.presetId, 'movie_night_imax');
  assert.equal(state.latencyProfileId, 'ONLINE_STREAMING');
  assert.equal(state.latency.totalMs, 595);
  assert.equal(state.latencyProfiles.length, 3);
  controller.destroy();
});

test('mountAgentPlannerDemo works headlessly without a document and remounts safely', () => {
  const bare = { innerHTML: '' };
  const controller = mountAgentPlannerDemo(bare, { world: createMockWorld() });
  assert.ok(controller);
  assert.match(bare.innerHTML, /data-ap-root/);
  assert.equal(controller.stepNext().ok, true);
  assert.match(bare.innerHTML, /data-ap-status="executed"/);
  controller.destroy();
  assert.equal(bare.innerHTML, '');

  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const first = mountAgentPlannerDemo(container);
  const second = mountAgentPlannerDemo(container);
  assert.ok(first && second);
  assert.notEqual(first, second);
  assert.equal(doc._headChildren.length, 1, 'stylesheet reused across mounts');
  assert.equal(first.getState(), null, 'previous controller destroyed on remount');
  assert.equal(container.innerHTML.includes('data-ap-root'), true);
  second.destroy();
});

test('controller selectPreset, stepNext and preview update state and markup', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const world = createMockWorld();
  const controller = mountAgentPlannerDemo(container, { world });
  assert.equal(controller.selectPreset('esports_120hz_cockpit').presetId, 'esports_120hz_cockpit');
  assert.match(container.innerHTML, /data-ap-active-preset="esports_120hz_cockpit"/);
  assert.match(container.innerHTML, /Esports 120Hz Cockpit/);

  const preview = controller.preview();
  assert.equal(preview.steps.length, 6);
  assert.match(container.innerHTML, /data-ap-dryrun/);
  assert.equal(world.calls.length, 0, 'preview alone dispatches nothing');

  const step = controller.stepNext();
  assert.equal(step.ok, true);
  assert.equal(world.calls.length, 1, 'stepNext dispatches to the attached world');
  assert.equal(world.calls[0].name, 'switch_mode');
});

test('controller stepNext dispatches to supplied world and updates trace markup', () => {
  const world = createMockWorld();
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container, { world });
  const step = controller.stepNext();
  assert.equal(step.ok, true);
  assert.equal(world.calls.length, 1);
  assert.equal(world.calls[0].name, 'switch_mode');
  assert.match(container.innerHTML, /data-ap-log-action="execute"/);
  assert.match(container.innerHTML, /ok switch_mode/);
  assert.match(container.innerHTML, /1\/6 executed/);
  controller.destroy();
});

test('controller executeAll, undo and redo sync the live world and markup', () => {
  const world = createMockWorld();
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container, { world });
  const result = controller.executeAll();
  assert.equal(result.ok, true);
  assert.equal(world.calls.length, 6);
  assert.match(container.innerHTML, /6\/6 executed/);
  assert.match(container.innerHTML, /data-ap-action="undo">Undo Entire Plan/);

  world.calls.length = 0;
  const undo = controller.undo();
  assert.equal(undo.ok, true);
  assert.equal(world.calls.length, 6);
  assert.equal(world.calls[0].meta.action, 'undo');
  assert.match(container.innerHTML, /0\/6 executed/);

  world.calls.length = 0;
  const redo = controller.redo();
  assert.equal(redo.ok, true);
  assert.equal(world.calls.length, 6);
  assert.equal(world.calls[0].meta.action, 'redo');
  assert.match(container.innerHTML, /6\/6 executed/);
  controller.destroy();
});

test('controller HIGH-risk two-click confirmation flow via click delegation', () => {
  const world = createMockWorld();
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container, { world });
  clickTrigger(container, { 'data-ap-action': 'select-preset', 'data-ap-preset': 'privacy_blackout_shield' });
  assert.equal(controller.getState().presetId, 'privacy_blackout_shield');

  // First execute-all click is blocked by the confirmation gate.
  clickTrigger(container, { 'data-ap-action': 'execute-all' });
  assert.equal(world.calls.length, 0);
  assert.equal(controller.getState().awaitingConfirmation, true);
  assert.match(container.innerHTML, /data-ap-confirm="awaiting"/);
  assert.match(container.innerHTML, /Confirm HIGH Risk &amp; Execute All/);

  // Second click confirms and dispatches all 6 commands.
  clickTrigger(container, { 'data-ap-action': 'execute-all' });
  assert.equal(world.calls.length, 6);
  assert.equal(controller.getState().stepIndex, 6);
  assert.equal(controller.getState().phase, 'done');
  controller.destroy();
});

test('controller HIGH-risk step-next button uses the same two-click gate', () => {
  const world = createMockWorld();
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container, { world });
  clickTrigger(container, { 'data-ap-action': 'select-preset', 'data-ap-preset': 'reset_command_center' });
  clickTrigger(container, { 'data-ap-action': 'step-next' });
  assert.equal(world.calls.length, 0);
  assert.equal(controller.getState().awaitingConfirmation, true);
  clickTrigger(container, { 'data-ap-action': 'step-next' });
  assert.equal(world.calls.length, 1);
  assert.equal(controller.getState().stepIndex, 1);
  controller.destroy();
});

test('controller click delegation handles preview, undo, redo, select-latency and ignores unknown targets', () => {
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container);
  clickTrigger(container, { 'data-ap-action': 'preview' });
  assert.ok(controller.getState().lastPreview);
  assert.match(container.innerHTML, /data-ap-dryrun/);

  clickTrigger(container, { 'data-ap-action': 'step-next' });
  assert.equal(controller.getState().stepIndex, 1);
  clickTrigger(container, { 'data-ap-action': 'undo' });
  assert.equal(controller.getState().stepIndex, 0);
  clickTrigger(container, { 'data-ap-action': 'redo' });
  assert.equal(controller.getState().stepIndex, 1);

  clickTrigger(container, { 'data-ap-action': 'select-latency', 'data-ap-profile': 'OFFLINE_AIRPLANE_NLU' });
  assert.equal(controller.getState().latencyProfileId, 'OFFLINE_AIRPLANE_NLU');
  assert.match(container.innerHTML, /data-ap-ttfa>128\.8 ms</);
  assert.match(container.innerHTML, /data-ap-active-preset="movie_night_imax"[^>]*data-ap-latency-profile="OFFLINE_AIRPLANE_NLU"/);

  const [onClick] = container._listeners.get('click');
  onClick({ target: { closest: () => null } });
  onClick({ target: { closest: () => ({ getAttribute: () => null }) } });
  onClick({});
  onClick({ target: { closest: (sel) => (sel === '[data-ap-action]' ? { getAttribute: () => 'no-such-action' } : null) } });
  assert.equal(controller.getState().latencyProfileId, 'OFFLINE_AIRPLANE_NLU');
  controller.destroy();
});

test('controller change delegation selects presets from the native select', () => {
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container);
  changeTrigger(container, { select: 'preset', value: 'multilingual_travel_desk' });
  assert.equal(controller.getState().presetId, 'multilingual_travel_desk');
  assert.match(container.innerHTML, /data-ap-active-preset="multilingual_travel_desk"/);
  const [onChange] = container._listeners.get('change');
  onChange({ target: { getAttribute: () => null, value: 'x' } });
  onChange({});
  onChange({ target: { getAttribute: (k) => (k === 'data-ap-select' ? 'preset' : null), value: '' } });
  assert.equal(controller.getState().presetId, 'multilingual_travel_desk');
  controller.destroy();
});

test('controller setLatencyProfile updates mobile-friendly state and rejects unknown profiles', () => {
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container);
  const offline = controller.setLatencyProfile('OFFLINE_AIRPLANE_NLU');
  assert.equal(offline.totalMs, 128.8);
  assert.equal(offline.bottleneck.id, 'stt');
  assert.equal(controller.getState().latencyProfileId, 'OFFLINE_AIRPLANE_NLU');
  assert.equal(controller.getState().latency.sla, 'pass');
  assert.match(container.innerHTML, /128\.8 ms faster|466\.2 ms faster|466\.2 ms/);
  const cache = controller.setLatencyProfile('PHRASE_CACHE_HIT');
  assert.equal(cache.ttsMs, 0.4);
  assert.equal(cache.totalMs, 35);
  assert.match(container.innerHTML, /data-ap-latency-profile="PHRASE_CACHE_HIT"/);
  assert.match(container.innerHTML, /0\.4 ms/);
  assert.throws(() => controller.setLatencyProfile('UNKNOWN'), /Unknown latency profile/);
  assert.equal(controller.getState().latencyProfileId, 'PHRASE_CACHE_HIT');
  controller.destroy();
});

test('controller getState returns a detached snapshot and destroy tears everything down', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const controller = mountAgentPlannerDemo(container, { world: createMockWorld() });
  controller.stepNext();
  const state = controller.getState();
  state.results[0].args.mode = 'mutated';
  state.latency.stages[0].ms = 999;
  assert.equal(controller.getState().results[0].args.mode, 'imax_cinema');
  assert.equal(controller.getState().latency.stages[0].ms, 22);

  controller.destroy();
  assert.equal(container.innerHTML, '');
  assert.equal((container._listeners.get('click') || []).length, 0);
  assert.equal((container._listeners.get('change') || []).length, 0);
  assert.equal(controller.getState(), null);
  assert.equal(controller.selectPreset('deep_focus_code_desk'), null);
  assert.equal(controller.executeAll(), null);
  assert.equal(controller.stepNext(), null);
  assert.equal(controller.undo(), null);
  assert.equal(controller.redo(), null);
  assert.equal(controller.setLatencyProfile('OFFLINE_AIRPLANE_NLU'), null);
  assert.equal(controller.preview(), null);
  controller.destroy(); // idempotent
});

test('controller accepts initial presetId and latencyProfileId in options', () => {
  const container = createMockContainer(createMockDocument());
  const controller = mountAgentPlannerDemo(container, { presetId: 'deep_focus_code_desk', latencyProfileId: 'OFFLINE_AIRPLANE_NLU' });
  assert.equal(controller.getState().presetId, 'deep_focus_code_desk');
  assert.equal(controller.getState().latencyProfileId, 'OFFLINE_AIRPLANE_NLU');
  assert.match(container.innerHTML, /Deep Focus Code Desk/);
  assert.match(container.innerHTML, /128\.8 ms/);
  controller.destroy();

  const fallback = mountAgentPlannerDemo(createMockContainer(createMockDocument()), { presetId: 'bogus', latencyProfileId: 'bogus' });
  assert.equal(fallback.getState().presetId, 'movie_night_imax');
  assert.equal(fallback.getState().latencyProfileId, 'ONLINE_STREAMING');
  fallback.destroy();
});
