// Blood Aura — Interactive Agentic Multi-Step Planner & Voice-to-Voice
// Latency Waterfall Inspector.
//
// Standalone, zero-dependency ES module for the Blood Aura marketing site.
// Pure data + helpers at the top are safe to import from Node tests and SSR:
// no DOM access happens at import time. `mountAgentPlannerDemo(containerEl,
// { world } = {})` renders an obsidian-glass lab with:
//   1. Multi-step agent plan builder (6 flagship spatial workflows, dry-run
//      preview, HIGH-risk confirmation gate, step/execute-all, transactional
//      undo/redo, live SpatialWorld dispatch when a world is supplied).
//   2. Voice-to-voice latency Gantt waterfall comparing Online ChatGPT
//      streaming (595 ms), NeuTTS phrase cache hit (35 ms) and 100% offline
//      airplane-mode NLU (128.8 ms), with NeuTTS 47 ms (0.4 ms cached) called
//      out on every profile.

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const roundTo = (value, places = 2) => {
  const f = 10 ** places;
  const rounded = Math.round((Number(value) + Number.EPSILON) * f) / f;
  return rounded === 0 ? 0 : rounded;
};
const round2 = (value) => roundTo(value, 2);

const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

const cloneArgs = (args) => {
  if (!args || typeof args !== 'object' || Array.isArray(args)) return {};
  return { ...args };
};

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

function deepFreeze(value) {
  if (!value || typeof value !== 'object' || Object.isFrozen(value)) return value;
  Object.freeze(value);
  for (const key of Object.keys(value)) deepFreeze(value[key]);
  return value;
}

/** Format a latency value in ms, trimming trailing zeroes: 595 ms, 128.8 ms, 0.4 ms. */
export function formatMs(ms) {
  const n = round2(finiteNumber(ms, 0));
  return `${Number.isInteger(n) ? n.toFixed(0) : String(n)} ms`;
}

/** Compact human-readable serialization of protocol command arguments. */
export function summarizeArgs(args) {
  if (!args || typeof args !== 'object') return 'no arguments';
  const entries = Object.entries(args);
  if (!entries.length) return 'no arguments';
  return entries
    .map(([key, value]) => `${key}: ${typeof value === 'string' ? value : JSON.stringify(value)}`)
    .join(' · ');
}

/* ═══════════════════════════════════════════════════════════════════════════
   1. Agent workflow presets (pure, frozen)
   ═══════════════════════════════════════════════════════════════════════════ */

export const RISK_LEVELS = Object.freeze(['LOW', 'MEDIUM', 'HIGH']);
export const DEFAULT_WORKFLOW_ID = 'movie_night_imax';

/**
 * Build the ordered automatic inverse chain for a list of plan steps.
 * Steps are reversed so the last protocol command is undone first; every step
 * must carry an `undo` descriptor (`{ command, args }`). Steps without one are
 * skipped so partial plans still produce a valid rollback chain.
 *
 * @param {Array<{command?: string, label?: string, undo?: {command?: string, args?: object} | string}>} steps
 * @returns {Array<{command: string, args: object, label: string, fromStepIndex: number, fromCommand: string|null}>}
 */
export function buildInverseSteps(steps) {
  if (!Array.isArray(steps)) return [];
  const inverse = [];
  for (let index = steps.length - 1; index >= 0; index -= 1) {
    const step = steps[index];
    if (!step || !step.undo) continue;
    const undo = step.undo;
    const command = typeof undo === 'string' ? undo : (undo.command ?? undo.name ?? null);
    if (!command) continue;
    const args = typeof undo === 'string' ? {} : cloneArgs(undo.args);
    const label = (typeof undo === 'object' && undo.label) || `Undo ${step.label || step.command || `step ${index + 1}`}`;
    inverse.push({
      command,
      args,
      label,
      fromStepIndex: index,
      fromCommand: step.command ?? null,
    });
  }
  return inverse;
}

const RAW_WORKFLOW_PRESETS = [
  {
    id: 'movie_night_imax',
    name: 'Movie Night IMAX',
    tagline: 'One sentence → blackout lenses, 90 Hz cinema, Cinema Bass, playback rolling.',
    rationale:
      'Turns the room into a 70° IMAX theater: full level-5 electrochromic blackout, balanced 90 Hz cinema refresh, warm Bose Cinema Bass and the media player rolling in one spoken sentence.',
    risk: 'MEDIUM',
    icon: '🎬',
    accent: '#ff2e58',
    steps: [
      {
        command: 'switch_mode',
        args: { mode: 'imax_cinema' },
        label: 'Enter IMAX Cinema mode',
        undo: { command: 'switch_mode', args: { mode: 'command_center' } },
      },
      {
        command: 'set_electrochromic_dimming',
        args: { level: 5 },
        label: 'Blackout lenses to level 5',
        undo: { command: 'set_electrochromic_dimming', args: { level: 2 } },
      },
      {
        command: 'set_refresh_rate',
        args: { hz: 90 },
        label: 'Lock balanced 90 Hz refresh',
        undo: { command: 'set_refresh_rate', args: { hz: 90 } },
      },
      {
        command: 'set_display_brightness',
        args: { percent: 92 },
        label: 'Raise Micro-OLED brightness to 92%',
        undo: { command: 'set_display_brightness', args: { percent: 85 } },
      },
      {
        command: 'audio_control',
        args: { eqPreset: 'cinema_bass', volumePercent: 82, spatialAnchorAudio: true },
        label: 'Bose Cinema Bass spatial mix',
        undo: { command: 'audio_control', args: { eqPreset: 'bose_spatial', volumePercent: 70, spatialAnchorAudio: true } },
      },
      {
        command: 'media_control',
        args: { action: 'play' },
        label: 'Roll playback',
        undo: { command: 'media_control', args: { action: 'pause' } },
      },
    ],
  },
  {
    id: 'esports_120hz_cockpit',
    name: 'Esports 120Hz Cockpit',
    tagline: 'Hyper Gaming, 120 Hz lock, DP-In low latency, FPS HUD + footstep EQ.',
    rationale:
      'Builds a competitive cockpit on the X1S: 120 Hz Micro-OLED refresh, DP-In passthrough with X1S low-latency mode, FPS and crosshair HUDs, directional Gaming Footsteps EQ and a curved 30° gaming layout.',
    risk: 'MEDIUM',
    icon: '🎮',
    accent: '#38bdf8',
    steps: [
      {
        command: 'switch_mode',
        args: { mode: 'hyper_gaming' },
        label: 'Enter Hyper Gaming mode',
        undo: { command: 'switch_mode', args: { mode: 'command_center' } },
      },
      {
        command: 'set_refresh_rate',
        args: { hz: 120 },
        label: 'Lock 120 Hz refresh',
        undo: { command: 'set_refresh_rate', args: { hz: 90 } },
      },
      {
        command: 'set_electrochromic_dimming',
        args: { level: 3 },
        label: 'Tint lenses to level 3',
        undo: { command: 'set_electrochromic_dimming', args: { level: 2 } },
      },
      {
        command: 'gaming_profile',
        args: { dpInEnabled: true, lowLatencyMode: true, fpsOverlay: true, crosshairHud: true },
        label: 'Arm DP-In, low latency + HUDs',
        undo: { command: 'gaming_profile', args: { dpInEnabled: true, lowLatencyMode: false, fpsOverlay: false, crosshairHud: false } },
      },
      {
        command: 'audio_control',
        args: { eqPreset: 'gaming_footsteps', volumePercent: 75, spatialAnchorAudio: true },
        label: 'Directional Gaming Footsteps EQ',
        undo: { command: 'audio_control', args: { eqPreset: 'bose_spatial', volumePercent: 70, spatialAnchorAudio: true } },
      },
      {
        command: 'arrange_workspace',
        args: { layout: 'gaming_cockpit', curvatureDeg: 30 },
        label: 'Curve the 30° gaming cockpit',
        undo: { command: 'arrange_workspace', args: { layout: 'panoramic_arc', curvatureDeg: 24 } },
      },
    ],
  },
  {
    id: 'deep_focus_code_desk',
    name: 'Deep Focus Code Desk',
    tagline: 'Focus Pod, VS Code front and center, stacked layout, Theo at 0.95×.',
    rationale:
      'Builds a distraction-free engineering desk: Focus Pod, a crisp 32 PPD VS Code panel, a stacked focus layout, level-3 deep-focus tint and clipped British narration from Theo at 0.95×.',
    risk: 'LOW',
    icon: '💻',
    accent: '#a78bfa',
    steps: [
      {
        command: 'switch_mode',
        args: { mode: 'focus_pod' },
        label: 'Enter Focus Pod',
        undo: { command: 'switch_mode', args: { mode: 'command_center' } },
      },
      {
        command: 'open_app',
        args: { target: 'vscode' },
        label: 'Open VS Code panel',
        undo: { command: 'close_app', args: { titleMatch: 'VS Code' } },
      },
      {
        command: 'arrange_workspace',
        args: { layout: 'stacked_focus', curvatureDeg: 16 },
        label: 'Stack panels into Focus layout',
        undo: { command: 'arrange_workspace', args: { layout: 'panoramic_arc', curvatureDeg: 24 } },
      },
      {
        command: 'set_electrochromic_dimming',
        args: { level: 3 },
        label: 'Deep-focus tint level 3',
        undo: { command: 'set_electrochromic_dimming', args: { level: 2 } },
      },
      {
        command: 'set_voice_persona',
        args: { voiceId: 'theo', speechRate: 0.95, spatialCaptions: true },
        label: 'Switch narration to Theo at 0.95×',
        undo: { command: 'set_voice_persona', args: { voiceId: 'amelia', speechRate: 1, spatialCaptions: true } },
      },
    ],
  },
  {
    id: 'multilingual_travel_desk',
    name: 'Multilingual Travel Desk',
    tagline: 'Camille en français, Voice Clarity EQ, travel browser, Prism Cyan glass.',
    rationale:
      'Turns Aura into a bilingual travel desk: Camille speaks French at 1.02× with spatial captions, Voice Clarity EQ lifts translation audio, a desktop browser panel floats alongside, and Prism Cyan glass finishes the desk.',
    risk: 'LOW',
    icon: '🌍',
    accent: '#f5c451',
    steps: [
      {
        command: 'switch_mode',
        args: { mode: 'focus_pod' },
        label: 'Switch to Focus Pod',
        undo: { command: 'switch_mode', args: { mode: 'command_center' } },
      },
      {
        command: 'set_voice_persona',
        args: { voiceId: 'camille', language: 'fr', speechRate: 1.02, spatialCaptions: true },
        label: 'Set Camille · French · 1.02×',
        undo: { command: 'set_voice_persona', args: { voiceId: 'amelia', language: 'en', speechRate: 1, spatialCaptions: true } },
      },
      {
        command: 'open_app',
        args: { target: 'chrome' },
        label: 'Open travel browser panel',
        undo: { command: 'close_app', args: { titleMatch: 'Chrome' } },
      },
      {
        command: 'audio_control',
        args: { eqPreset: 'voice_clarity', volumePercent: 68, spatialAnchorAudio: true },
        label: 'Voice Clarity EQ for translations',
        undo: { command: 'audio_control', args: { eqPreset: 'bose_spatial', volumePercent: 70, spatialAnchorAudio: true } },
      },
      {
        command: 'customize_theme',
        args: { preset: 'prism_cyan', borderGlow: 0.6, panelOpacity: 0.62 },
        label: 'Apply Prism Cyan spatial glass',
        undo: { command: 'customize_theme', args: { preset: 'blood_crimson', borderGlow: 0.72, panelOpacity: 0.62 } },
      },
    ],
  },
  {
    id: 'privacy_blackout_shield',
    name: 'Privacy Blackout Shield',
    tagline: 'Level 5 blackout, muted Bose, HUDs off, hand rays hidden — HIGH risk.',
    rationale:
      'Seals the spatial workspace: full electrochromic blackout, dimmed Micro-OLED, muted Bose output and spatial anchors, every DP-In and gaming HUD off, bare-hand rays hidden and obsidian glass at 45% opacity. HIGH risk because it silences sensors and overlays in one sweep.',
    risk: 'HIGH',
    icon: '🛡️',
    accent: '#ff2e58',
    steps: [
      {
        command: 'set_electrochromic_dimming',
        args: { level: 5 },
        label: 'Full level-5 blackout',
        undo: { command: 'set_electrochromic_dimming', args: { level: 2 } },
      },
      {
        command: 'set_display_brightness',
        args: { percent: 35 },
        label: 'Dim Micro-OLED to 35%',
        undo: { command: 'set_display_brightness', args: { percent: 85 } },
      },
      {
        command: 'audio_control',
        args: { mute: true, spatialAnchorAudio: false },
        label: 'Mute Bose output + spatial anchors',
        undo: { command: 'audio_control', args: { mute: false, volumePercent: 70, eqPreset: 'bose_spatial', spatialAnchorAudio: true } },
      },
      {
        command: 'gaming_profile',
        args: { dpInEnabled: false, lowLatencyMode: false, fpsOverlay: false, crosshairHud: false },
        label: 'Disable DP-In and gaming HUDs',
        undo: { command: 'gaming_profile', args: { dpInEnabled: true, lowLatencyMode: true, fpsOverlay: true, crosshairHud: true } },
      },
      {
        command: 'toggle_hand_rays',
        args: { raysVisible: false, palmMenuHand: 'left' },
        label: 'Hide hand rays',
        undo: { command: 'toggle_hand_rays', args: { raysVisible: true, palmMenuHand: 'left' } },
      },
      {
        command: 'customize_theme',
        args: { preset: 'obsidian_gold', borderGlow: 0.2, panelOpacity: 0.45 },
        label: 'Obsidian glass at 45% opacity',
        undo: { command: 'customize_theme', args: { preset: 'blood_crimson', borderGlow: 0.72, panelOpacity: 0.62 } },
      },
    ],
  },
  {
    id: 'reset_command_center',
    name: 'Reset Command Center',
    tagline: 'Back to 90 Hz, level-2 tint, panoramic arc, 85% OLED — HIGH risk.',
    rationale:
      'Resets Blood Aura to its calm Command Center baseline: 90 Hz balanced refresh, panoramic arc at 24° curvature, level-2 tint, 85% Micro-OLED and Blood Crimson glass. HIGH risk because it overrides every active tuning at once.',
    risk: 'HIGH',
    icon: '🔄',
    accent: '#2dffb3',
    steps: [
      {
        command: 'switch_mode',
        args: { mode: 'command_center' },
        label: 'Return to Command Center',
        undo: { command: 'switch_mode', args: { mode: 'spatial_party' } },
      },
      {
        command: 'arrange_workspace',
        args: { layout: 'panoramic_arc', curvatureDeg: 24 },
        label: 'Panoramic Arc layout at 24°',
        undo: { command: 'arrange_workspace', args: { layout: 'carousel_ring', curvatureDeg: 18 } },
      },
      {
        command: 'set_electrochromic_dimming',
        args: { level: 2 },
        label: 'Balanced tint level 2',
        undo: { command: 'set_electrochromic_dimming', args: { level: 4 } },
      },
      {
        command: 'set_refresh_rate',
        args: { hz: 90 },
        label: 'Balanced 90 Hz refresh',
        undo: { command: 'set_refresh_rate', args: { hz: 120 } },
      },
      {
        command: 'set_display_brightness',
        args: { percent: 85 },
        label: 'Micro-OLED brightness 85%',
        undo: { command: 'set_display_brightness', args: { percent: 100 } },
      },
      {
        command: 'customize_theme',
        args: { preset: 'blood_crimson', borderGlow: 0.72, panelOpacity: 0.62 },
        label: 'Blood Crimson glass baseline',
        undo: { command: 'customize_theme', args: { preset: 'prism_cyan', borderGlow: 0.6, panelOpacity: 0.62 } },
      },
    ],
  },
];

function buildWorkflowPreset(raw) {
  const steps = raw.steps.map((step, index) => ({
    id: `${raw.id}-step-${index + 1}`,
    index,
    command: step.command,
    args: cloneArgs(step.args),
    label: step.label,
    undo: {
      command: step.undo.command,
      args: cloneArgs(step.undo.args),
      label: `Undo ${step.label}`,
    },
  }));
  const undoSteps = buildInverseSteps(steps);
  return deepFreeze({
    ...raw,
    steps,
    undoSteps,
    stepCount: steps.length,
    requiresConfirmation: raw.risk === 'HIGH',
  });
}

const WORKFLOW_LIST = RAW_WORKFLOW_PRESETS.map(buildWorkflowPreset);
const WORKFLOW_INDEX = {};
for (const preset of WORKFLOW_LIST) WORKFLOW_INDEX[preset.id] = preset;

// Object keyed by workflow id (Object.keys/entries give the six slugs) with
// non-enumerable array helpers so list-style consumers also work seamlessly.
Object.defineProperties(WORKFLOW_INDEX, {
  length: { value: WORKFLOW_LIST.length, enumerable: false },
  map: { value: (fn, thisArg) => WORKFLOW_LIST.map(fn, thisArg), enumerable: false },
  filter: { value: (fn, thisArg) => WORKFLOW_LIST.filter(fn, thisArg), enumerable: false },
  find: { value: (fn, thisArg) => WORKFLOW_LIST.find(fn, thisArg), enumerable: false },
  forEach: { value: (fn, thisArg) => WORKFLOW_LIST.forEach(fn, thisArg), enumerable: false },
  reduce: { value: (fn, initial) => WORKFLOW_LIST.reduce(fn, initial), enumerable: false },
  some: { value: (fn, thisArg) => WORKFLOW_LIST.some(fn, thisArg), enumerable: false },
  every: { value: (fn, thisArg) => WORKFLOW_LIST.every(fn, thisArg), enumerable: false },
  slice: { value: (...args) => WORKFLOW_LIST.slice(...args), enumerable: false },
  at: { value: (index) => WORKFLOW_LIST.at(index), enumerable: false },
  [Symbol.iterator]: { value: () => WORKFLOW_LIST[Symbol.iterator](), enumerable: false },
});

export const AGENT_WORKFLOW_PRESETS = Object.freeze(WORKFLOW_INDEX);
export const AGENT_WORKFLOW_PRESET_BY_ID = AGENT_WORKFLOW_PRESETS;
export const AGENT_WORKFLOW_PRESET_IDS = Object.freeze(WORKFLOW_LIST.map((preset) => preset.id));
export const AGENT_WORKFLOW_LIST = Object.freeze(WORKFLOW_LIST);

/** Resolve a workflow preset by id (or pass through a preset object). */
export function getWorkflowPreset(id) {
  if (id && typeof id === 'object' && typeof id.id === 'string') {
    return AGENT_WORKFLOW_PRESETS[id.id] ?? null;
  }
  if (typeof id !== 'string') return null;
  return AGENT_WORKFLOW_PRESETS[id] ?? null;
}

/* ═══════════════════════════════════════════════════════════════════════════
   2. Voice-to-voice latency profiles & waterfall math (pure, frozen)
   ═══════════════════════════════════════════════════════════════════════════ */

export const DEFAULT_LATENCY_PROFILE_ID = 'ONLINE_STREAMING';

const RAW_LATENCY_PROFILES = {
  ONLINE_STREAMING: {
    id: 'ONLINE_STREAMING',
    label: 'Online · OpenAI ChatGPT Subscription',
    shortLabel: 'Online Streaming',
    tagline: 'Wake → Cloud STT → OpenAI TTFT → first clause → NeuTTS → Bose = 595 ms',
    description:
      'Full cloud round-trip: always-on wake word, streaming cloud STT, OpenAI subscription TTFT over SSE, first-clause boundary, on-device NeuTTS Mini 1 and Bose open-ear output.',
    accent: '#ff2e58',
    stages: [
      {
        id: 'wake',
        name: 'Wake',
        label: 'Wake Word',
        vendor: 'Aura 4-mic VAD',
        detail: 'Always-on local wake detector',
        ms: 22,
        budgetMs: 25,
        hardLimitMs: 40,
      },
      {
        id: 'stt',
        name: 'STT',
        label: 'Cloud STT',
        vendor: 'Streaming transcription',
        detail: 'Speech-to-text round trip over network',
        ms: 95,
        budgetMs: 100,
        hardLimitMs: 160,
      },
      {
        id: 'llm',
        name: 'OpenAI TTFT',
        label: 'OpenAI TTFT',
        vendor: 'OpenAI ChatGPT subscription SSE',
        detail: 'Time to first token from cloud model',
        ms: 310,
        budgetMs: 220,
        hardLimitMs: 380,
      },
      {
        id: 'clause',
        name: 'Clause',
        label: 'First-Clause Boundary',
        vendor: 'Streaming clause cut',
        detail: 'Wait for a speakable clause before TTS',
        ms: 110,
        budgetMs: 90,
        hardLimitMs: 160,
      },
      {
        id: 'tts',
        name: 'NeuTTS',
        label: 'NeuTTS Mini 1',
        vendor: 'On-device neural TTS',
        detail: 'First audio chunk synthesized locally on XREAL Aura',
        ms: 47,
        budgetMs: 50,
        hardLimitMs: 80,
        highlight: true,
        cached: false,
      },
      {
        id: 'bose',
        name: 'Bose',
        label: 'Bose Open-Ear Output',
        vendor: 'Spatial DAC + driver',
        detail: 'Acoustic output path to open-ear speakers',
        ms: 11,
        budgetMs: 12,
        hardLimitMs: 20,
      },
    ],
  },
  PHRASE_CACHE_HIT: {
    id: 'PHRASE_CACHE_HIT',
    label: 'NeuTTS Phrase Cache Hit',
    shortLabel: 'Phrase Cache',
    tagline: 'Wake → local phrase cache → 0.4 ms cached NeuTTS → Bose = 35 ms',
    description:
      'A repeated command hits the on-device phrase cache: wake word, local hash lookup, 0.4 ms cached NeuTTS PCM replay and Bose output — no STT and no LLM.',
    accent: '#2dffb3',
    stages: [
      {
        id: 'wake',
        name: 'Wake',
        label: 'Wake Word',
        vendor: 'Aura 4-mic VAD',
        detail: 'Always-on local wake detector',
        ms: 22,
        budgetMs: 25,
        hardLimitMs: 40,
      },
      {
        id: 'cache_lookup',
        name: 'Cache Lookup',
        label: 'Phrase Cache Lookup',
        vendor: 'Local .mtv phrase store',
        detail: 'Hash match against cached cloned-voice phrases',
        ms: 1.6,
        budgetMs: 8,
        hardLimitMs: 20,
      },
      {
        id: 'tts',
        name: 'NeuTTS',
        label: 'NeuTTS Cached Replay',
        vendor: 'On-device cached PCM',
        detail: '0.4 ms cached TTS replay — phrase cache hit',
        ms: 0.4,
        budgetMs: 2,
        hardLimitMs: 5,
        highlight: true,
        cached: true,
      },
      {
        id: 'bose',
        name: 'Bose',
        label: 'Bose Open-Ear Output',
        vendor: 'Spatial DAC + driver',
        detail: 'Acoustic output path to open-ear speakers',
        ms: 11,
        budgetMs: 12,
        hardLimitMs: 20,
      },
    ],
  },
  OFFLINE_AIRPLANE_NLU: {
    id: 'OFFLINE_AIRPLANE_NLU',
    label: 'Offline · Airplane Mode NLU',
    shortLabel: 'Offline Airplane',
    tagline: 'Wake → Whisper Tiny → local NLU → NeuTTS → Bose = 128.8 ms',
    description:
      '100% on-device with radios off: wake word, on-device Whisper Tiny STT, local intent NLU, NeuTTS Mini 1 and Bose output never touch the network.',
    accent: '#38bdf8',
    stages: [
      {
        id: 'wake',
        name: 'Wake',
        label: 'Wake Word',
        vendor: 'Aura 4-mic VAD',
        detail: 'Always-on local wake detector',
        ms: 22,
        budgetMs: 25,
        hardLimitMs: 40,
      },
      {
        id: 'stt',
        name: 'STT',
        label: 'Whisper Tiny STT',
        vendor: 'On-device Whisper Tiny',
        detail: 'Local speech-to-text with radios off',
        ms: 48,
        budgetMs: 110,
        hardLimitMs: 180,
      },
      {
        id: 'nlu',
        name: 'Local NLU',
        label: 'Local NLU',
        vendor: 'On-device intent parser',
        detail: 'Maps transcript to one of 24 Blood Aura tools',
        ms: 0.8,
        budgetMs: 15,
        hardLimitMs: 30,
      },
      {
        id: 'tts',
        name: 'NeuTTS',
        label: 'NeuTTS Mini 1',
        vendor: 'On-device neural TTS',
        detail: 'First audio chunk synthesized locally on XREAL Aura',
        ms: 47,
        budgetMs: 50,
        hardLimitMs: 80,
        highlight: true,
        cached: false,
      },
      {
        id: 'bose',
        name: 'Bose',
        label: 'Bose Open-Ear Output',
        vendor: 'Spatial DAC + driver',
        detail: 'Acoustic output path to open-ear speakers',
        ms: 11,
        budgetMs: 12,
        hardLimitMs: 20,
      },
    ],
  },
};

function buildLatencyProfile(raw) {
  const stages = raw.stages.map((stage, index) => deepFreeze({
    index,
    ...stage,
    name: stage.name || stage.label,
    ms: round2(stage.ms),
  }));
  const totalMs = round2(stages.reduce((sum, stage) => sum + stage.ms, 0));
  const ttsStage = stages.find((stage) => stage.id === 'tts') || null;
  return deepFreeze({
    ...raw,
    stages,
    totalMs,
    ttfaMs: totalMs,
    stageCount: stages.length,
    ttsMs: ttsStage ? ttsStage.ms : 0,
  });
}

export const LATENCY_PROFILES = deepFreeze(
  Object.fromEntries(
    Object.entries(RAW_LATENCY_PROFILES).map(([id, raw]) => [id, buildLatencyProfile({ ...raw, id })]),
  ),
);

export const LATENCY_PROFILE_IDS = Object.freeze(Object.keys(LATENCY_PROFILES));

/**
 * Classify a latency measurement against stage/total budgets.
 *   <= budgetMs               → 'pass'
 *   > budgetMs && <= hardMs   → 'warn'
 *   > hardLimitMs             → 'fail'
 */
export function classifyLatencySla(ms, budgetMs, hardLimitMs = budgetMs * 1.5) {
  const value = Number(ms);
  const budget = Number(budgetMs);
  const hard = Number(hardLimitMs);
  if (!Number.isFinite(value) || !Number.isFinite(budget) || !Number.isFinite(hard)) {
    throw new Error('classifyLatencySla expects finite ms, budgetMs and hardLimitMs values.');
  }
  if (value <= budget) return 'pass';
  if (value <= hard) return 'warn';
  return 'fail';
}

/**
 * Compute the full cumulative voice-to-voice latency waterfall for a profile.
 * Returns exact start/end offsets per stage, total TTFA ms, aggregate + per-stage
 * SLA classification, bottleneck stage and offline/cache savings vs online.
 *
 * @param {string|object} [profileOrId]
 */
export function computeLatencyWaterfall(profileOrId = DEFAULT_LATENCY_PROFILE_ID) {
  let profile;
  if (profileOrId === null || profileOrId === undefined) {
    profile = LATENCY_PROFILES[DEFAULT_LATENCY_PROFILE_ID];
  } else if (typeof profileOrId === 'string') {
    profile = LATENCY_PROFILES[profileOrId];
    if (!profile) throw new Error(`Unknown latency profile "${profileOrId}".`);
  } else if (typeof profileOrId === 'object' && Array.isArray(profileOrId.stages)) {
    profile = profileOrId;
  } else {
    throw new Error('computeLatencyWaterfall expects a latency profile id or profile object.');
  }
  if (!profile.stages.length) throw new Error('Latency profile has no stages.');

  let cursor = 0;
  let totalBudget = 0;
  let totalHard = 0;

  const timedStages = profile.stages.map((stage, index) => {
    const ms = round2(Number(stage.ms));
    if (!Number.isFinite(ms) || ms < 0) {
      throw new Error(`Latency stage "${stage.id ?? index}" has an invalid ms value.`);
    }
    const budgetMs = round2(Number(stage.budgetMs ?? stage.budget ?? ms));
    const hardLimitMs = round2(Number(stage.hardLimitMs ?? stage.hardLimit ?? budgetMs * 1.5));
    if (!Number.isFinite(budgetMs) || !Number.isFinite(hardLimitMs)) {
      throw new Error(`Latency stage "${stage.id ?? index}" has invalid budget limits.`);
    }
    const startMs = cursor;
    const endMs = round2(cursor + ms);
    const sla = classifyLatencySla(ms, budgetMs, hardLimitMs);
    cursor = endMs;
    totalBudget = round2(totalBudget + budgetMs);
    totalHard = round2(totalHard + hardLimitMs);
    const id = stage.id ?? `stage-${index}`;
    const label = stage.label || stage.name || id;
    return {
      ...stage,
      index,
      id,
      name: stage.name || label,
      label,
      ms,
      startMs,
      endMs,
      budgetMs,
      hardLimitMs,
      sla,
      status: sla,
    };
  });

  const totalMs = round2(cursor);
  if (!(totalMs > 0)) throw new Error('Latency profile total must be greater than 0 ms.');

  let bottleneckStage = timedStages[0];
  for (const stage of timedStages) {
    if (stage.ms > bottleneckStage.ms) bottleneckStage = stage;
  }
  const stages = timedStages.map((stage) => ({
    ...stage,
    sharePct: round2((stage.ms / totalMs) * 100),
  }));
  const totalSla = classifyLatencySla(totalMs, totalBudget, totalHard);
  const stageRank = { pass: 0, warn: 1, fail: 2 };
  const worstStageSla = timedStages.reduce(
    (worst, stage) => (stageRank[stage.sla] > stageRank[worst] ? stage.sla : worst),
    'pass',
  );
  const overallSla = stageRank[worstStageSla] > stageRank[totalSla] ? worstStageSla : totalSla;
  const bottleneck = {
    id: bottleneckStage.id,
    name: bottleneckStage.name,
    label: bottleneckStage.label,
    ms: bottleneckStage.ms,
    index: bottleneckStage.index,
    sharePct: round2((bottleneckStage.ms / totalMs) * 100),
  };
  const ttsStage = stages.find((stage) => stage.id === 'tts') || null;
  const onlineTotal = LATENCY_PROFILES.ONLINE_STREAMING.totalMs;

  return {
    id: profile.id || 'CUSTOM',
    label: profile.label || profile.id || 'Custom Latency Profile',
    shortLabel: profile.shortLabel || profile.label || profile.id || 'Profile',
    tagline: profile.tagline || '',
    description: profile.description || profile.tagline || '',
    accent: profile.accent || '#ff2e58',
    stages,
    stageCount: stages.length,
    totalMs,
    ttfaMs: totalMs,
    budgetMs: totalBudget,
    hardLimitMs: totalHard,
    totalBudgetMs: totalBudget,
    totalHardLimitMs: totalHard,
    sla: overallSla,
    status: overallSla,
    totalSla: overallSla,
    bottleneck,
    bottleneckStage: bottleneck,
    bottleneckStageId: bottleneck.id,
    bottleneckMs: bottleneck.ms,
    ttsStage,
    ttsMs: ttsStage ? ttsStage.ms : 0,
    savingsVsOnlineMs: round2(onlineTotal - totalMs),
    speedupVsOnline: totalMs > 0 ? round2(onlineTotal / totalMs) : 0,
  };
}

/* ═══════════════════════════════════════════════════════════════════════════
   3. Transactional planner session (pure state machine, optional world)
   ═══════════════════════════════════════════════════════════════════════════ */

const MAX_LOG_ENTRIES = 60;
const MAX_UNDO_DEPTH = 40;

function worldTakesCommandObject(world) {
  if (!world || typeof world.execute !== 'function') return false;
  if (typeof world.listCommands === 'function' || 'windows' in world || 'revision' in world) return false;
  let source = '';
  try {
    source = Function.prototype.toString.call(world.execute);
  } catch {
    source = '';
  }
  let params = '';
  const fnMatch = /^[^(]*\(([^)]*)\)/.exec(source.replace(/^\s*(?:async\s*)?/, ''));
  if (fnMatch) {
    params = fnMatch[1];
  } else {
    const arrowMatch = /^(?:async\s*)?\(?([^)=]*)\)?\s*=>/.exec(source.trim());
    if (arrowMatch) params = arrowMatch[1];
  }
  const trimmed = params.trim();
  if (trimmed) {
    if (trimmed.includes(',')) return false;
    const first = trimmed.replace(/^\.\.\./, '').replace(/=.*$/, '').trim();
    if (/^\{/.test(first)) return true;
    if (/^(name|commandName|cmdName)$/i.test(first)) return false;
    if (/^(cmd|command|entry|payload|obj|record|request|action|spec)$/i.test(first)) return true;
  }
  return world.execute.length <= 1;
}

/**
 * Create a planner session around an optional Blood Aura SpatialWorld.
 * Supports dry-run previews, step-by-step execution, one-shot execute-all,
 * HIGH-risk confirmation gating, transactional undo/redo and live
 * `world.execute(...)` dispatch. Works headlessly with no world (simulation).
 *
 * @param {object|null} [world]
 * @param {{presetId?: string}} [options]
 */
export function createPlannerSession(world = null, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  let targetWorld = world && typeof world === 'object' ? world : null;
  let preset = getWorkflowPreset(opts.presetId) || AGENT_WORKFLOW_PRESETS[DEFAULT_WORKFLOW_ID];

  let stepIndex = 0;
  let phase = 'idle';
  let awaitingConfirmation = false;
  let armed = false;
  let results = [];
  let lastPreview = null;
  let lastError = null;
  let activeTxId = null;
  let txSeq = 0;
  let logSeq = 0;
  let undoStack = [];
  let redoStack = [];
  let worldLog = [];
  const listeners = new Set();

  function pushLog(entry) {
    worldLog.push(entry);
    if (worldLog.length > MAX_LOG_ENTRIES) worldLog.splice(0, worldLog.length - MAX_LOG_ENTRIES);
  }

  function copyResult(entry) {
    return {
      stepIndex: entry.stepIndex,
      command: entry.command,
      args: cloneArgs(entry.args),
      label: entry.label,
      ok: Boolean(entry.ok),
      message: entry.message || '',
      simulated: Boolean(entry.simulated),
      record: entry.record ?? null,
      at: entry.at,
      undo: entry.undo ? { command: entry.undo.command, args: cloneArgs(entry.undo.args) } : null,
    };
  }

  function clonePreview(preview) {
    if (!preview) return null;
    return {
      presetId: preview.presetId,
      presetName: preview.presetName,
      risk: preview.risk,
      rationale: preview.rationale,
      requiresConfirmation: preview.requiresConfirmation,
      stepCount: preview.stepCount,
      alreadyExecuted: preview.alreadyExecuted,
      steps: preview.steps.map((step) => ({
        ...step,
        args: cloneArgs(step.args),
        undo: { command: step.undo.command, args: cloneArgs(step.undo.args) },
      })),
      undoSteps: preview.undoSteps.map((step) => ({
        ...step,
        args: cloneArgs(step.args),
      })),
      note: preview.note,
    };
  }

  function stateSnapshot() {
    return {
      presetId: preset.id,
      presetName: preset.name,
      preset,
      risk: preset.risk,
      rationale: preset.rationale,
      tagline: preset.tagline,
      stepIndex,
      executedCount: stepIndex,
      totalSteps: preset.steps.length,
      remainingSteps: Math.max(0, preset.steps.length - stepIndex),
      phase,
      requiresConfirmation: preset.risk === 'HIGH',
      awaitingConfirmation,
      confirmed: armed,
      canExecute: stepIndex < preset.steps.length,
      canUndo: undoStack.length > 0,
      canRedo: redoStack.length > 0,
      undoDepth: undoStack.length,
      redoDepth: redoStack.length,
      results: results.map(copyResult),
      lastPreview: clonePreview(lastPreview),
      lastError: lastError ? { ...lastError } : null,
      history: worldLog.slice(-12).map((entry) => ({ ...entry, args: cloneArgs(entry.args) })),
      worldAttached: Boolean(targetWorld && typeof targetWorld.execute === 'function'),
    };
  }

  function emit(reason = 'change') {
    const snapshot = stateSnapshot();
    for (const listener of [...listeners]) {
      try {
        listener(snapshot, session, reason);
      } catch {
        // A faulty UI listener must never break the planner state machine.
      }
    }
  }

  function invokeWorld(command, args, action) {
    const safeArgs = cloneArgs(args);
    let outcome;
    if (!targetWorld || typeof targetWorld.execute !== 'function') {
      outcome = {
        ok: true,
        simulated: true,
        record: null,
        message: `Simulated ${command} · ${summarizeArgs(safeArgs)}`,
      };
    } else {
      try {
        let raw;
        if (worldTakesCommandObject(targetWorld)) {
          raw = targetWorld.execute({ name: command, args: cloneArgs(safeArgs), source: 'agent-planner', action });
        } else {
          raw = targetWorld.execute(command, cloneArgs(safeArgs), { source: 'agent-planner', action });
        }
        if (raw === false) {
          outcome = { ok: false, simulated: false, record: null, error: `${command} was rejected.`, message: '' };
        } else if (raw && typeof raw === 'object' && raw.ok === false) {
          const error = String(raw.error || raw.message || `${command} failed.`);
          outcome = { ok: false, simulated: false, record: raw, error, message: String(raw.message || '') };
        } else {
          const record = raw && typeof raw === 'object' ? raw : null;
          outcome = {
            ok: true,
            simulated: false,
            record,
            message: String(record?.message ?? `${command} accepted.`),
          };
        }
      } catch (error) {
        outcome = {
          ok: false,
          simulated: false,
          record: null,
          error: error instanceof Error ? error.message : String(error),
          message: '',
        };
      }
    }
    logSeq += 1;
    const logEntry = {
      seq: logSeq,
      action,
      command,
      args: cloneArgs(safeArgs),
      ok: outcome.ok,
      simulated: Boolean(outcome.simulated),
      message: outcome.ok ? outcome.message : '',
      error: outcome.ok ? null : (outcome.error || `${command} failed.`),
      at: Date.now(),
    };
    pushLog(logEntry);
    return {
      ...outcome,
      command,
      args: cloneArgs(safeArgs),
      action,
      seq: logEntry.seq,
    };
  }

  function authorize(confirmOptions) {
    if (preset.risk !== 'HIGH') return true;
    if (confirmOptions && confirmOptions.confirm === true) return true;
    if (confirmOptions && confirmOptions.confirm === false) return false;
    if (armed) return true;
    return false;
  }

  function ensureTransaction() {
    let top = undoStack[undoStack.length - 1];
    if (!top || top.id !== activeTxId) {
      top = {
        id: `tx-${(txSeq += 1)}`,
        presetId: preset.id,
        presetName: preset.name,
        risk: preset.risk,
        steps: [],
        createdAt: Date.now(),
        updatedAt: Date.now(),
      };
      undoStack.push(top);
      if (undoStack.length > MAX_UNDO_DEPTH) undoStack.shift();
      activeTxId = top.id;
      redoStack = [];
    }
    return top;
  }

  function selectPreset(id) {
    const next = getWorkflowPreset(id);
    if (!next) throw new Error(`Unknown workflow preset "${id}".`);
    preset = next;
    stepIndex = 0;
    phase = 'idle';
    awaitingConfirmation = false;
    armed = false;
    results = [];
    lastPreview = null;
    lastError = null;
    activeTxId = null;
    emit('preset');
    return stateSnapshot();
  }

  function preview() {
    lastPreview = {
      presetId: preset.id,
      presetName: preset.name,
      risk: preset.risk,
      rationale: preset.rationale,
      requiresConfirmation: preset.risk === 'HIGH',
      stepCount: preset.steps.length,
      alreadyExecuted: stepIndex,
      steps: preset.steps.map((step, index) => ({
        index,
        command: step.command,
        args: cloneArgs(step.args),
        label: step.label,
        undo: { command: step.undo.command, args: cloneArgs(step.undo.args) },
        executed: index < stepIndex,
      })),
      undoSteps: preset.undoSteps.map((step) => ({ ...step, args: cloneArgs(step.args) })),
      note: 'Dry-run preview only — no commands were dispatched to the world.',
    };
    if (phase === 'idle') phase = 'preview';
    emit('preview');
    return clonePreview(lastPreview);
  }

  function confirmPlan() {
    if (preset.risk === 'HIGH') {
      armed = true;
      awaitingConfirmation = false;
      if (phase === 'awaiting_confirmation') phase = 'preview';
      emit('confirm');
    }
    return stateSnapshot();
  }

  function stepNext(stepOptions = {}) {
    const confirmOptions = stepOptions && typeof stepOptions === 'object' ? stepOptions : {};
    if (stepIndex >= preset.steps.length) {
      return {
        ok: false,
        alreadyComplete: true,
        done: true,
        message: 'Plan is already fully executed.',
        presetId: preset.id,
        state: stateSnapshot(),
      };
    }
    if (!authorize(confirmOptions)) {
      awaitingConfirmation = true;
      phase = 'awaiting_confirmation';
      emit('confirm');
      return {
        ok: false,
        blocked: true,
        requiresConfirmation: true,
        risk: preset.risk,
        presetId: preset.id,
        stepIndex,
        totalSteps: preset.steps.length,
        message: `HIGH-risk plan "${preset.name}" requires explicit confirmation before any command runs.`,
        state: stateSnapshot(),
      };
    }
    armed = false;
    const executedIndex = stepIndex;
    const step = preset.steps[executedIndex];
    const response = invokeWorld(step.command, step.args, 'execute');
    if (!response.ok) {
      lastError = {
        kind: 'execute',
        stepIndex: executedIndex,
        command: step.command,
        error: response.error || `${step.command} failed.`,
        at: Date.now(),
      };
      phase = 'error';
      emit('error');
      return {
        ok: false,
        failed: true,
        error: lastError.error,
        stepIndex: executedIndex,
        command: step.command,
        result: response,
        presetId: preset.id,
        state: stateSnapshot(),
      };
    }
    const entry = {
      stepIndex: executedIndex,
      command: step.command,
      args: cloneArgs(step.args),
      label: step.label,
      ok: true,
      message: response.message,
      simulated: Boolean(response.simulated),
      record: response.record ?? null,
      at: Date.now(),
      undo: { command: step.undo.command, args: cloneArgs(step.undo.args) },
    };
    const tx = ensureTransaction();
    tx.steps.push({
      stepIndex: executedIndex,
      command: step.command,
      args: cloneArgs(step.args),
      undo: { command: step.undo.command, args: cloneArgs(step.undo.args) },
      label: step.label,
      result: entry,
    });
    tx.updatedAt = Date.now();
    results.push(entry);
    lastError = null;
    awaitingConfirmation = false;
    stepIndex += 1;
    if (stepIndex >= preset.steps.length) {
      phase = 'done';
      activeTxId = null;
    } else {
      phase = 'running';
    }
    emit('step');
    return {
      ok: true,
      presetId: preset.id,
      stepIndex: executedIndex,
      nextIndex: stepIndex,
      totalSteps: preset.steps.length,
      remaining: preset.steps.length - stepIndex,
      command: step.command,
      message: response.message,
      record: response.record ?? null,
      simulated: Boolean(response.simulated),
      complete: stepIndex >= preset.steps.length,
      state: stateSnapshot(),
    };
  }

  function executeAll(execOptions = {}) {
    const confirmOptions = execOptions && typeof execOptions === 'object' ? execOptions : {};
    if (stepIndex >= preset.steps.length) {
      return {
        ok: true,
        alreadyComplete: true,
        executed: [],
        executedCount: 0,
        totalSteps: preset.steps.length,
        stepIndex,
        message: 'Plan is already fully executed.',
        presetId: preset.id,
        state: stateSnapshot(),
      };
    }
    if (!authorize(confirmOptions)) {
      awaitingConfirmation = true;
      phase = 'awaiting_confirmation';
      emit('confirm');
      return {
        ok: false,
        blocked: true,
        requiresConfirmation: true,
        risk: preset.risk,
        presetId: preset.id,
        stepIndex,
        totalSteps: preset.steps.length,
        message: `HIGH-risk plan "${preset.name}" requires explicit confirmation before any command runs.`,
        state: stateSnapshot(),
      };
    }
    armed = false;
    const startIndex = stepIndex;
    const executed = [];
    let failure = null;

    for (let index = startIndex; index < preset.steps.length; index += 1) {
      const step = preset.steps[index];
      const response = invokeWorld(step.command, step.args, 'execute');
      if (!response.ok) {
        failure = {
          stepIndex: index,
          command: step.command,
          error: response.error || `${step.command} failed.`,
          result: response,
        };
        break;
      }
      executed.push({
        stepIndex: index,
        command: step.command,
        args: cloneArgs(step.args),
        label: step.label,
        ok: true,
        message: response.message,
        simulated: Boolean(response.simulated),
        record: response.record ?? null,
        at: Date.now(),
        undo: { command: step.undo.command, args: cloneArgs(step.undo.args) },
      });
    }

    if (failure) {
      const rollback = [];
      for (let index = executed.length - 1; index >= 0; index -= 1) {
        const entry = executed[index];
        const inverse = invokeWorld(entry.undo.command, entry.undo.args, 'rollback');
        rollback.push({
          stepIndex: entry.stepIndex,
          command: entry.undo.command,
          args: cloneArgs(entry.undo.args),
          ok: inverse.ok,
          message: inverse.ok ? inverse.message : '',
          error: inverse.ok ? null : inverse.error,
          record: inverse.record ?? null,
          simulated: Boolean(inverse.simulated),
        });
      }
      lastError = {
        kind: 'execute',
        stepIndex: failure.stepIndex,
        command: failure.command,
        error: failure.error,
        rolledBack: true,
        at: Date.now(),
      };
      phase = 'error';
      emit('error');
      return {
        ok: false,
        failed: true,
        rolledBack: true,
        error: failure.error,
        failure,
        executedCount: executed.length,
        rolledBackCount: rollback.length,
        rollback,
        presetId: preset.id,
        state: stateSnapshot(),
      };
    }

    const tx = ensureTransaction();
    for (const entry of executed) {
      tx.steps.push({
        stepIndex: entry.stepIndex,
        command: entry.command,
        args: cloneArgs(entry.args),
        undo: { command: entry.undo.command, args: cloneArgs(entry.undo.args) },
        label: entry.label,
        result: entry,
      });
      results.push(entry);
    }
    tx.updatedAt = Date.now();
    stepIndex = preset.steps.length;
    phase = 'done';
    awaitingConfirmation = false;
    armed = false;
    lastError = null;
    activeTxId = null;
    emit('executed');
    return {
      ok: true,
      presetId: preset.id,
      executed,
      executedCount: executed.length,
      totalSteps: preset.steps.length,
      stepIndex,
      records: executed.map((entry) => entry.record),
      message: `Executed ${executed.length} ${executed.length === 1 ? 'step' : 'steps'} for ${preset.name}.`,
      state: stateSnapshot(),
    };
  }

  function undo() {
    if (!undoStack.length) {
      return { ok: false, empty: true, undid: 0, message: 'Nothing to undo.', state: stateSnapshot() };
    }
    const tx = undoStack.pop();
    const undoResults = [];
    let allOk = true;
    for (let index = tx.steps.length - 1; index >= 0; index -= 1) {
      const step = tx.steps[index];
      const response = invokeWorld(step.undo.command, step.undo.args, 'undo');
      undoResults.push({
        stepIndex: step.stepIndex,
        command: step.undo.command,
        args: cloneArgs(step.undo.args),
        ok: response.ok,
        message: response.ok ? response.message : (response.error || response.message),
        error: response.ok ? null : (response.error || `${step.undo.command} failed during undo.`),
        record: response.record ?? null,
        simulated: Boolean(response.simulated),
      });
      if (!response.ok) {
        allOk = false;
        lastError = {
          kind: 'undo',
          stepIndex: step.stepIndex,
          command: step.undo.command,
          error: response.error || `${step.undo.command} failed during undo.`,
          at: Date.now(),
        };
      }
    }
    redoStack.push({ ...tx, undoResults, undoneAt: Date.now() });
    if (activeTxId === tx.id) activeTxId = null;
    if (tx.presetId === preset.id) {
      stepIndex = 0;
      results = [];
      phase = 'undone';
      awaitingConfirmation = false;
      armed = false;
      lastPreview = null;
    } else if (phase === 'awaiting_confirmation') {
      awaitingConfirmation = false;
      phase = 'idle';
    }
    if (allOk) lastError = null;
    emit('undo');
    return {
      ok: allOk,
      partial: !allOk,
      empty: false,
      undid: tx.steps.length,
      undone: tx.steps.length,
      presetId: tx.presetId,
      presetName: tx.presetName,
      undoResults,
      message: allOk
        ? `Undid ${tx.steps.length} ${tx.steps.length === 1 ? 'step' : 'steps'} of ${tx.presetName}.`
        : `Undo finished with ${undoResults.filter((entry) => !entry.ok).length} failed inverse command(s).`,
      state: stateSnapshot(),
    };
  }

  function redo() {
    if (!redoStack.length) {
      return { ok: false, empty: true, redone: 0, message: 'Nothing to redo.', state: stateSnapshot() };
    }
    const tx = redoStack[redoStack.length - 1];
    const redoResults = [];
    let failure = null;
    for (let index = 0; index < tx.steps.length; index += 1) {
      const step = tx.steps[index];
      const response = invokeWorld(step.command, step.args, 'redo');
      if (!response.ok) {
        failure = {
          index,
          stepIndex: step.stepIndex,
          command: step.command,
          error: response.error || `${step.command} failed during redo.`,
        };
        break;
      }
      redoResults.push({
        stepIndex: step.stepIndex,
        command: step.command,
        args: cloneArgs(step.args),
        label: step.label,
        ok: true,
        message: response.message,
        simulated: Boolean(response.simulated),
        record: response.record ?? null,
        at: Date.now(),
        undo: { command: step.undo.command, args: cloneArgs(step.undo.args) },
      });
    }
    if (failure) {
      const rollback = [];
      for (let index = redoResults.length - 1; index >= 0; index -= 1) {
        const applied = redoResults[index];
        const step = tx.steps.find((candidate) => candidate.stepIndex === applied.stepIndex) || tx.steps[index];
        const inverse = invokeWorld(step.undo.command, step.undo.args, 'rollback');
        rollback.push({
          stepIndex: applied.stepIndex,
          command: step.undo.command,
          args: cloneArgs(step.undo.args),
          ok: inverse.ok,
          message: inverse.ok ? inverse.message : '',
          error: inverse.ok ? null : inverse.error,
          simulated: Boolean(inverse.simulated),
        });
      }
      lastError = {
        kind: 'redo',
        stepIndex: failure.stepIndex,
        command: failure.command,
        error: failure.error,
        rolledBack: true,
        at: Date.now(),
      };
      phase = 'error';
      emit('error');
      return {
        ok: false,
        failed: true,
        rolledBack: true,
        error: failure.error,
        failure,
        rollback,
        presetId: tx.presetId,
        state: stateSnapshot(),
      };
    }
    redoStack.pop();
    const restored = {
      id: `tx-${(txSeq += 1)}`,
      presetId: tx.presetId,
      presetName: tx.presetName,
      risk: tx.risk,
      steps: tx.steps.map((step, index) => ({
        stepIndex: step.stepIndex,
        command: step.command,
        args: cloneArgs(step.args),
        undo: { command: step.undo.command, args: cloneArgs(step.undo.args) },
        label: step.label,
        result: redoResults[index],
      })),
      createdAt: tx.createdAt,
      updatedAt: Date.now(),
    };
    undoStack.push(restored);
    if (restored.presetId === preset.id) {
      stepIndex = Math.min(preset.steps.length, restored.steps.length);
      results = redoResults.map((entry) => ({ ...entry }));
      phase = stepIndex >= preset.steps.length ? 'done' : 'running';
      awaitingConfirmation = false;
      armed = false;
      lastError = null;
      lastPreview = null;
      activeTxId = stepIndex >= preset.steps.length ? null : restored.id;
    }
    emit('redo');
    return {
      ok: true,
      empty: false,
      redone: redoResults.length,
      presetId: tx.presetId,
      presetName: tx.presetName,
      redoResults,
      message: `Redid ${redoResults.length} ${redoResults.length === 1 ? 'step' : 'steps'} of ${tx.presetName}.`,
      state: stateSnapshot(),
    };
  }

  function reset(resetOptions = {}) {
    const resetOpts = resetOptions && typeof resetOptions === 'object' ? resetOptions : {};
    stepIndex = 0;
    results = [];
    lastPreview = null;
    lastError = null;
    phase = 'idle';
    awaitingConfirmation = false;
    armed = false;
    activeTxId = null;
    if (resetOpts.clearHistory === true) {
      undoStack = [];
      redoStack = [];
      worldLog = [];
    }
    emit('reset');
    return stateSnapshot();
  }

  const session = {
    getState: stateSnapshot,
    getPreset: () => preset,
    listPresets: () => AGENT_WORKFLOW_PRESET_IDS.map((id) => AGENT_WORKFLOW_PRESETS[id]),
    subscribe(listener) {
      if (typeof listener !== 'function') return () => {};
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    selectPreset,
    preview,
    dryRun: preview,
    confirmPlan,
    stepNext,
    executeAll,
    undo,
    redo,
    reset,
    getHistory: () => worldLog.map((entry) => ({ ...entry, args: cloneArgs(entry.args) })),
    getWorld: () => targetWorld,
    setWorld(next) {
      targetWorld = next && typeof next === 'object' ? next : null;
      emit('world');
      return stateSnapshot();
    },
  };
  return session;
}

/* ═══════════════════════════════════════════════════════════════════════════
   4. Scoped obsidian-glass CSS (injected once per document)
   ═══════════════════════════════════════════════════════════════════════════ */

export const AGENT_PLANNER_STYLE_ID = 'agent-planner-demo-styles';

export const AGENT_PLANNER_CSS = `
.ap-demo {
  --ap-bg: #07060a;
  --ap-bg-2: #100b12;
  --ap-panel: rgba(20, 14, 22, 0.78);
  --ap-panel-strong: rgba(27, 18, 30, 0.92);
  --ap-line: rgba(255, 255, 255, 0.085);
  --ap-line-strong: rgba(255, 255, 255, 0.16);
  --ap-text: #f6f0f2;
  --ap-muted: #a99ca6;
  --ap-dim: #7c707a;
  --ap-crimson: #ff2e58;
  --ap-rose: #ff6b8b;
  --ap-cyan: #38bdf8;
  --ap-mint: #2dffb3;
  --ap-amber: #f5c451;
  --ap-violet: #a78bfa;
  --ap-radius: 22px;
  position: relative;
  box-sizing: border-box;
  width: 100%;
  color: var(--ap-text);
  font-family: Inter, "Segoe UI", system-ui, -apple-system, sans-serif;
  font-size: 14px;
  line-height: 1.5;
  padding: clamp(14px, 2.4vw, 28px);
  border-radius: calc(var(--ap-radius) + 6px);
  border: 1px solid var(--ap-line);
  background:
    radial-gradient(1200px 520px at 12% -12%, rgba(255, 46, 88, 0.18), transparent 60%),
    radial-gradient(900px 480px at 94% 8%, rgba(56, 189, 248, 0.12), transparent 62%),
    radial-gradient(700px 420px at 50% 110%, rgba(167, 139, 250, 0.1), transparent 60%),
    linear-gradient(160deg, #0a070c 0%, #0d0911 48%, #08060b 100%);
  box-shadow: 0 28px 80px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  overflow: hidden;
  isolation: isolate;
}
.ap-demo::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.024) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.024) 1px, transparent 1px);
  background-size: 44px 44px;
  mask-image: radial-gradient(circle at 50% 20%, black, transparent 82%);
  z-index: -1;
}
.ap-demo *, .ap-demo *::before, .ap-demo *::after { box-sizing: border-box; }
.ap-demo button, .ap-demo select { font: inherit; color: inherit; }
.ap-demo code { font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; }

.ap-head {
  display: flex;
  flex-wrap: wrap;
  gap: 14px 22px;
  align-items: flex-end;
  justify-content: space-between;
  margin-bottom: 18px;
}
.ap-head-copy { max-width: 720px; }
.ap-kicker {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ap-rose);
  margin-bottom: 6px;
}
.ap-kicker::before {
  content: "";
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--ap-crimson);
  box-shadow: 0 0 12px var(--ap-crimson);
}
.ap-title {
  margin: 0 0 6px;
  font-size: clamp(21px, 2.6vw, 31px);
  line-height: 1.08;
  letter-spacing: -0.02em;
  font-weight: 800;
  background: linear-gradient(96deg, #fff 8%, #ffd3dc 48%, #9fe6ff 96%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.ap-sub { margin: 0; color: var(--ap-muted); font-size: 13px; max-width: 68ch; }
.ap-badges { display: flex; flex-wrap: wrap; gap: 8px; }
.ap-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 999px;
  border: 1px solid var(--ap-line-strong);
  background: rgba(255, 255, 255, 0.035);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.02em;
  color: #e9dfe4;
  white-space: nowrap;
}
.ap-badge.is-hot { border-color: rgba(255, 46, 88, 0.45); color: #ffd4dd; background: rgba(255, 46, 88, 0.12); }
.ap-badge.is-cool { border-color: rgba(45, 255, 179, 0.35); color: #c9ffec; background: rgba(45, 255, 179, 0.08); }

.ap-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.04fr) minmax(0, 0.96fr);
  gap: 16px;
  align-items: start;
}
@media (max-width: 1020px) {
  .ap-grid { grid-template-columns: minmax(0, 1fr); }
}

.ap-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: clamp(14px, 2vw, 20px);
  border-radius: var(--ap-radius);
  border: 1px solid var(--ap-line);
  background: linear-gradient(168deg, rgba(27, 19, 30, 0.86), rgba(13, 10, 17, 0.82));
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.055), 0 16px 38px rgba(0, 0, 0, 0.32);
  backdrop-filter: blur(18px) saturate(1.18);
  -webkit-backdrop-filter: blur(18px) saturate(1.18);
  min-width: 0;
}
.ap-card-head { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 6px 12px; }
.ap-card-title { margin: 0; font-size: 15px; font-weight: 800; letter-spacing: 0.01em; }
.ap-card-tag { font-size: 11px; color: var(--ap-muted); letter-spacing: 0.04em; text-transform: uppercase; }

.ap-presets { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.ap-preset-select {
  width: 100%;
  padding: 9px 12px;
  border-radius: 12px;
  border: 1px solid var(--ap-line-strong);
  background: rgba(9, 7, 12, 0.85);
  color: var(--ap-text);
  outline: none;
}
.ap-preset-select:focus-visible { border-color: var(--ap-crimson); box-shadow: 0 0 0 3px rgba(255, 46, 88, 0.22); }
.ap-preset-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
@media (max-width: 560px) {
  .ap-preset-grid { grid-template-columns: minmax(0, 1fr); }
}
.ap-preset-btn {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 10px;
  border-radius: 13px;
  border: 1px solid var(--ap-line);
  background: rgba(255, 255, 255, 0.028);
  color: #e9e1e5;
  cursor: pointer;
  text-align: left;
  transition: border-color 160ms ease, background 160ms ease, transform 160ms ease;
  min-width: 0;
}
.ap-preset-btn:hover { border-color: rgba(255, 255, 255, 0.22); background: rgba(255, 255, 255, 0.055); transform: translateY(-1px); }
.ap-preset-btn.is-active {
  border-color: rgba(255, 46, 88, 0.62);
  background: linear-gradient(140deg, rgba(255, 46, 88, 0.18), rgba(56, 189, 248, 0.08));
  box-shadow: 0 0 0 1px rgba(255, 46, 88, 0.25), 0 8px 22px rgba(255, 46, 88, 0.14);
}
.ap-preset-icon { font-size: 16px; flex: 0 0 auto; }
.ap-preset-name { flex: 1 1 auto; font-size: 12px; font-weight: 700; letter-spacing: 0.01em; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.ap-risk {
  display: inline-flex;
  align-items: center;
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 9.5px;
  font-weight: 800;
  letter-spacing: 0.09em;
  text-transform: uppercase;
  border: 1px solid transparent;
  flex: 0 0 auto;
}
.ap-risk-low { color: #b9ffe8; background: rgba(45, 255, 179, 0.12); border-color: rgba(45, 255, 179, 0.35); }
.ap-risk-medium { color: #ffe8b0; background: rgba(245, 196, 81, 0.12); border-color: rgba(245, 196, 81, 0.38); }
.ap-risk-high { color: #ffd0da; background: rgba(255, 46, 88, 0.16); border-color: rgba(255, 46, 88, 0.58); box-shadow: 0 0 14px rgba(255, 46, 88, 0.22); }

.ap-plan-meta {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 12px 14px;
  border-radius: 15px;
  border: 1px solid var(--ap-line);
  background: rgba(8, 6, 11, 0.48);
}
.ap-meta-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.ap-meta-name { font-weight: 800; font-size: 14px; }
.ap-meta-pill {
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.04em;
  color: var(--ap-muted);
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid var(--ap-line);
  background: rgba(255, 255, 255, 0.03);
}
.ap-rationale { margin: 0; color: var(--ap-muted); font-size: 12.5px; }
.ap-tagline { margin: 0; color: #d9ccd3; font-size: 12px; }

.ap-pipeline { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 7px; }
.ap-step {
  display: flex;
  gap: 10px;
  padding: 10px 11px;
  border-radius: 14px;
  border: 1px solid var(--ap-line);
  background: rgba(255, 255, 255, 0.022);
  transition: border-color 160ms ease, background 160ms ease, opacity 160ms ease;
}
.ap-step-index {
  flex: 0 0 auto;
  width: 26px;
  height: 26px;
  display: grid;
  place-items: center;
  border-radius: 9px;
  border: 1px solid var(--ap-line-strong);
  background: rgba(0, 0, 0, 0.34);
  font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace;
  font-size: 10.5px;
  font-weight: 700;
  color: var(--ap-muted);
}
.ap-step-body { min-width: 0; flex: 1 1 auto; display: flex; flex-direction: column; gap: 3px; }
.ap-step-top { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 4px 8px; }
.ap-step-label { font-size: 12.5px; font-weight: 700; color: #f2e9ed; }
.ap-step-state {
  font-size: 9.5px;
  font-weight: 800;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--ap-dim);
}
.ap-step-cmd {
  font-size: 11px;
  color: #9fe6ff;
  overflow-wrap: anywhere;
}
.ap-step-args { font-size: 11px; color: var(--ap-muted); overflow-wrap: anywhere; }
.ap-step-undo { font-size: 10.5px; color: var(--ap-dim); overflow-wrap: anywhere; }
.ap-step-undo code { color: #c4b5fd; }
.ap-step-msg { font-size: 11px; color: #b9ffe8; overflow-wrap: anywhere; }
.ap-step.is-next { border-color: rgba(56, 189, 248, 0.55); background: rgba(56, 189, 248, 0.08); }
.ap-step.is-next .ap-step-index { border-color: rgba(56, 189, 248, 0.6); color: #c9efff; }
.ap-step.is-next .ap-step-state { color: #8cd8ff; }
.ap-step.is-done { border-color: rgba(45, 255, 179, 0.34); background: rgba(45, 255, 179, 0.055); }
.ap-step.is-done .ap-step-index { border-color: rgba(45, 255, 179, 0.5); color: #b9ffe8; }
.ap-step.is-done .ap-step-state { color: var(--ap-mint); }
.ap-step.is-error { border-color: rgba(255, 46, 88, 0.72); background: rgba(255, 46, 88, 0.1); }
.ap-step.is-error .ap-step-index { border-color: rgba(255, 46, 88, 0.7); color: #ffd0da; }
.ap-step.is-error .ap-step-state { color: var(--ap-rose); }

.ap-controls { display: flex; flex-wrap: wrap; gap: 8px; }
.ap-btn {
  appearance: none;
  border: 1px solid var(--ap-line-strong);
  background: rgba(255, 255, 255, 0.04);
  color: #f3ecf0;
  padding: 9px 12px;
  border-radius: 12px;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.01em;
  cursor: pointer;
  transition: transform 150ms ease, border-color 150ms ease, background 150ms ease, box-shadow 150ms ease;
  white-space: nowrap;
}
.ap-btn:hover:not(:disabled) { transform: translateY(-1px); border-color: rgba(255, 255, 255, 0.3); background: rgba(255, 255, 255, 0.075); }
.ap-btn:focus-visible, .ap-preset-btn:focus-visible, .ap-latency-tab:focus-visible, .ap-compare-card:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px rgba(56, 189, 248, 0.32);
}
.ap-btn:disabled { opacity: 0.38; cursor: not-allowed; }
.ap-btn-primary {
  border-color: rgba(255, 46, 88, 0.72);
  background: linear-gradient(140deg, #ff2e58, #c9133c);
  box-shadow: 0 10px 22px rgba(255, 46, 88, 0.28), inset 0 1px 0 rgba(255, 255, 255, 0.28);
  color: #fff;
}
.ap-btn-primary:hover:not(:disabled) { background: linear-gradient(140deg, #ff486c, #d91b46); border-color: #ff8aa3; }
.ap-btn-ghost { border-color: rgba(56, 189, 248, 0.42); color: #c9efff; background: rgba(56, 189, 248, 0.08); }
.ap-btn-mint { border-color: rgba(45, 255, 179, 0.42); color: #c3ffea; background: rgba(45, 255, 179, 0.08); }

.ap-confirm {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  padding: 10px 12px;
  border-radius: 13px;
  border: 1px solid rgba(255, 46, 88, 0.64);
  background: linear-gradient(130deg, rgba(255, 46, 88, 0.2), rgba(245, 196, 81, 0.1));
  color: #ffe1e7;
  font-size: 12px;
  box-shadow: 0 0 24px rgba(255, 46, 88, 0.16);
  animation: ap-pulse 1.7s ease-in-out infinite;
}
.ap-confirm-armed { border-color: rgba(45, 255, 179, 0.5); background: rgba(45, 255, 179, 0.09); color: #c9ffec; animation: none; }
@keyframes ap-pulse {
  0%, 100% { box-shadow: 0 0 16px rgba(255, 46, 88, 0.14); }
  50% { box-shadow: 0 0 30px rgba(255, 46, 88, 0.34); }
}

.ap-dryrun {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 11px 12px;
  border-radius: 14px;
  border: 1px dashed rgba(167, 139, 250, 0.55);
  background: rgba(167, 139, 250, 0.07);
  font-size: 11.5px;
}
.ap-dryrun-head { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 4px 10px; font-size: 10px; font-weight: 800; letter-spacing: 0.1em; text-transform: uppercase; color: #d7c8ff; }
.ap-dryrun-list { margin: 0; padding: 0; list-style: none; display: flex; flex-direction: column; gap: 4px; }
.ap-dryrun-list li { display: flex; flex-wrap: wrap; gap: 6px; align-items: baseline; color: var(--ap-muted); overflow-wrap: anywhere; }
.ap-dryrun-list li.is-executed { opacity: 0.55; text-decoration: line-through; }
.ap-dryrun-idx { color: var(--ap-dim); font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 10px; }
.ap-dryrun-list code { color: #9fe6ff; }
.ap-dryrun-undo { color: var(--ap-muted); overflow-wrap: anywhere; }
.ap-dryrun-undo code { color: #c4b5fd; }
.ap-dryrun-undo strong { color: #e6dcff; }
.ap-dryrun-note { color: var(--ap-dim); font-size: 10.5px; }

.ap-error {
  padding: 9px 11px;
  border-radius: 12px;
  border: 1px solid rgba(255, 46, 88, 0.55);
  background: rgba(255, 46, 88, 0.12);
  color: #ffd0da;
  font-size: 12px;
  overflow-wrap: anywhere;
}

.ap-log {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 10px 12px;
  border-radius: 14px;
  border: 1px solid var(--ap-line);
  background: rgba(4, 3, 6, 0.5);
  font-size: 11px;
  max-height: 210px;
  overflow: auto;
}
.ap-log-head { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 6px; font-size: 9.5px; font-weight: 800; letter-spacing: 0.1em; text-transform: uppercase; color: var(--ap-dim); }
.ap-log-head span { color: var(--ap-cyan); font-weight: 700; letter-spacing: 0.04em; text-transform: none; }
.ap-log-row { display: grid; grid-template-columns: 58px minmax(0, auto) minmax(0, 1fr); gap: 6px; align-items: baseline; color: var(--ap-muted); }
.ap-log-row code { color: #c9efff; overflow-wrap: anywhere; }
.ap-log-row.is-fail code { color: #ff9bb1; }
.ap-log-action { font-size: 9px; font-weight: 800; letter-spacing: 0.08em; text-transform: uppercase; color: var(--ap-dim); }
.ap-log-row[data-ap-log-action="undo"] .ap-log-action { color: var(--ap-violet); }
.ap-log-row[data-ap-log-action="redo"] .ap-log-action { color: var(--ap-amber); }
.ap-log-row[data-ap-log-action="rollback"] .ap-log-action { color: var(--ap-rose); }
.ap-log-msg { overflow-wrap: anywhere; }
.ap-log-empty { color: var(--ap-dim); font-size: 11px; padding: 3px 0; }

.ap-latency-tabs { display: flex; flex-wrap: wrap; gap: 8px; }
.ap-latency-tab {
  flex: 1 1 150px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 4px 8px;
  padding: 9px 11px;
  border-radius: 13px;
  border: 1px solid var(--ap-line);
  background: rgba(255, 255, 255, 0.028);
  color: #e9e1e5;
  cursor: pointer;
  text-align: left;
  transition: border-color 160ms ease, background 160ms ease, transform 160ms ease;
}
.ap-latency-tab:hover { transform: translateY(-1px); border-color: rgba(255, 255, 255, 0.22); }
.ap-latency-tab.is-active {
  border-color: rgba(56, 189, 248, 0.62);
  background: linear-gradient(140deg, rgba(56, 189, 248, 0.16), rgba(45, 255, 179, 0.06));
  box-shadow: 0 0 0 1px rgba(56, 189, 248, 0.22);
}
.ap-latency-tab-name { font-size: 11px; font-weight: 700; }
.ap-latency-tab-ms { font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 12px; font-weight: 800; color: #fff; }

.ap-ttfa {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 14px 15px;
  border-radius: 16px;
  border: 1px solid var(--ap-line-strong);
  background:
    radial-gradient(320px 120px at 6% 0%, rgba(255, 46, 88, 0.2), transparent 70%),
    linear-gradient(150deg, rgba(24, 16, 27, 0.92), rgba(9, 7, 13, 0.9));
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.07);
}
.ap-ttfa-left { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.ap-ttfa-label { font-size: 10.5px; font-weight: 700; letter-spacing: 0.08em; text-transform: uppercase; color: var(--ap-muted); }
.ap-ttfa-value {
  font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace;
  font-size: clamp(30px, 4.4vw, 46px);
  font-weight: 800;
  line-height: 1.02;
  letter-spacing: -0.04em;
  color: #fff;
  text-shadow: 0 0 28px rgba(255, 46, 88, 0.35);
}
.ap-ttfa-side { display: flex; flex-direction: column; align-items: flex-end; gap: 5px; }
.ap-ttfa-budget { font-size: 10.5px; color: var(--ap-muted); }

.ap-sla {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid transparent;
  font-size: 9.5px;
  font-weight: 800;
  letter-spacing: 0.09em;
  text-transform: uppercase;
  line-height: 1.45;
  white-space: nowrap;
}
.ap-sla-pass { color: #b9ffe8; background: rgba(45, 255, 179, 0.13); border-color: rgba(45, 255, 179, 0.4); }
.ap-sla-warn { color: #ffe8b0; background: rgba(245, 196, 81, 0.14); border-color: rgba(245, 196, 81, 0.45); }
.ap-sla-fail { color: #ffd0da; background: rgba(255, 46, 88, 0.18); border-color: rgba(255, 46, 88, 0.6); }

.ap-bottleneck {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 9px;
  padding: 9px 12px;
  border-radius: 12px;
  border: 1px solid rgba(245, 196, 81, 0.32);
  background: rgba(245, 196, 81, 0.07);
  font-size: 12px;
  color: #f7e6bd;
}
.ap-bottleneck-label { font-size: 9.5px; font-weight: 800; letter-spacing: 0.1em; text-transform: uppercase; color: var(--ap-amber); }
.ap-bottleneck strong { color: #fff; }
.ap-bottleneck span:last-child { color: #e4d3a8; }

.ap-svg-wrap {
  border-radius: 15px;
  border: 1px solid var(--ap-line);
  background: rgba(4, 3, 7, 0.56);
  padding: 8px;
  overflow-x: auto;
}
.ap-waterfall-svg { display: block; width: 100%; min-width: 560px; height: auto; }
.ap-svg-grid line { stroke: rgba(255, 255, 255, 0.08); stroke-width: 1; stroke-dasharray: 3 4; }
.ap-svg-tick { fill: #8d7f89; font-size: 9px; font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; }
.ap-svg-lane { fill: #b9aab4; font-size: 10.5px; font-weight: 700; }
.ap-svg-lane.is-active { fill: #ffffff; }
.ap-svg-bar { transition: opacity 160ms ease; }
.ap-svg-bar.is-dim { opacity: 0.38; }
.ap-svg-bar.is-tts { stroke: #ffffff; stroke-opacity: 0.55; stroke-width: 0.8; }
.ap-sla-fill-pass { fill: #2dffb3; }
.ap-sla-fill-warn { fill: #f5c451; }
.ap-sla-fill-fail { fill: #ff2e58; }
.ap-svg-ms { fill: #d8cbd2; font-size: 9.5px; font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; }
.ap-svg-ms.is-dim { fill: #7e707b; }

.ap-stage-list { display: flex; flex-direction: column; gap: 5px; }
.ap-stage-row {
  display: grid;
  grid-template-columns: minmax(0, 1.35fr) minmax(0, 0.95fr) auto auto;
  gap: 4px 10px;
  align-items: center;
  padding: 8px 10px;
  border-radius: 12px;
  border: 1px solid var(--ap-line);
  background: rgba(255, 255, 255, 0.022);
  font-size: 11px;
}
.ap-stage-row.ap-stage-head {
  border: 0;
  background: transparent;
  padding: 0 10px;
  font-size: 9px;
  font-weight: 800;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--ap-dim);
}
.ap-stage-head span:nth-child(3), .ap-stage-head span:nth-child(4) { text-align: right; }
.ap-stage-name { display: flex; flex-direction: column; min-width: 0; }
.ap-stage-name strong { font-size: 12px; color: #f4ecf0; }
.ap-stage-name span { color: var(--ap-dim); font-size: 10px; overflow-wrap: anywhere; }
.ap-stage-window { font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 10px; color: var(--ap-muted); }
.ap-stage-ms { display: flex; flex-direction: column; align-items: flex-end; font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 11px; color: #fff; }
.ap-stage-share { font-size: 9px; color: var(--ap-dim); }
.ap-stage-row .ap-sla { justify-self: end; }
.ap-stage-track {
  grid-column: 1 / -1;
  height: 4px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.06);
  overflow: hidden;
}
.ap-stage-fill { display: block; height: 100%; border-radius: inherit; }
.ap-fill-pass { background: linear-gradient(90deg, rgba(45, 255, 179, 0.55), #2dffb3); }
.ap-fill-warn { background: linear-gradient(90deg, rgba(245, 196, 81, 0.55), #f5c451); }
.ap-fill-fail { background: linear-gradient(90deg, rgba(255, 46, 88, 0.55), #ff2e58); }
.ap-stage-row.ap-stage-tts {
  border-color: rgba(255, 46, 88, 0.44);
  background: linear-gradient(130deg, rgba(255, 46, 88, 0.12), rgba(45, 255, 179, 0.06));
  box-shadow: inset 0 0 0 1px rgba(255, 46, 88, 0.12);
}
.ap-stage-row.ap-stage-tts .ap-stage-name strong { color: #ffd7e0; }

.ap-compare { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
@media (max-width: 640px) {
  .ap-compare { grid-template-columns: minmax(0, 1fr); }
}
.ap-compare-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  padding: 9px 10px;
  border-radius: 13px;
  border: 1px solid var(--ap-line);
  background: rgba(255, 255, 255, 0.025);
  cursor: pointer;
  text-align: left;
  transition: border-color 160ms ease, background 160ms ease, transform 160ms ease;
  min-width: 0;
}
.ap-compare-card:hover { transform: translateY(-1px); border-color: rgba(255, 255, 255, 0.24); }
.ap-compare-card.is-active { border-color: rgba(45, 255, 179, 0.5); background: rgba(45, 255, 179, 0.07); }
.ap-compare-name { font-size: 10px; font-weight: 800; letter-spacing: 0.06em; text-transform: uppercase; color: var(--ap-muted); }
.ap-compare-total { font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 16px; font-weight: 800; color: #fff; }
.ap-compare-meta { font-size: 10px; color: var(--ap-muted); overflow-wrap: anywhere; }
.ap-compare-card .ap-sla { margin-top: 2px; }

.ap-tts-callout {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  padding: 10px 12px;
  border-radius: 13px;
  border: 1px solid rgba(255, 46, 88, 0.36);
  background: linear-gradient(130deg, rgba(255, 46, 88, 0.12), rgba(255, 107, 139, 0.05));
  font-size: 11.5px;
  color: #ffdbe3;
}
.ap-tts-callout strong { color: #fff; }
.ap-tts-dot {
  flex: 0 0 auto;
  width: 8px;
  height: 8px;
  margin-top: 5px;
  border-radius: 50%;
  background: var(--ap-crimson);
  box-shadow: 0 0 12px var(--ap-crimson);
}

.ap-latency-note { margin: 0; font-size: 11px; color: var(--ap-dim); }
.ap-footnote { margin: 14px 2px 0; font-size: 10.5px; color: var(--ap-dim); letter-spacing: 0.02em; }

@media (max-width: 560px) {
  .ap-demo { padding: 12px; border-radius: 20px; }
  .ap-controls .ap-btn { flex: 1 1 calc(50% - 8px); text-align: center; }
  .ap-stage-row { grid-template-columns: minmax(0, 1fr) auto; }
  .ap-stage-window { grid-column: 1 / -1; grid-row: 2; }
  .ap-stage-head { display: none; }
}

@media (prefers-reduced-motion: reduce) {
  .ap-demo *, .ap-demo *::before, .ap-demo *::after {
    animation-duration: 0.001ms !important;
    animation-iteration-count: 1 !important;
    transition-duration: 0.001ms !important;
  }
}
`;

/** Inject the demo stylesheet once per document. Safe no-op without a DOM. */
export function ensureAgentPlannerStyles(doc) {
  if (!doc || !doc.head || typeof doc.createElement !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(AGENT_PLANNER_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = AGENT_PLANNER_STYLE_ID;
  style.textContent = AGENT_PLANNER_CSS;
  doc.head.appendChild(style);
  return style;
}

/* ═══════════════════════════════════════════════════════════════════════════
   5. Markup builder (pure string rendering, fully escaped)
   ═══════════════════════════════════════════════════════════════════════════ */

function formatSlaLabel(sla) {
  return String(sla || '').toUpperCase();
}

function renderPresetSelector(state) {
  const preset = state.preset;
  const options = AGENT_WORKFLOW_PRESET_IDS.map((id) => {
    const item = AGENT_WORKFLOW_PRESETS[id];
    return `<option value="${escapeHtml(id)}"${id === state.presetId ? ' selected' : ''}>${escapeHtml(item.name)} · ${escapeHtml(item.risk)}</option>`;
  }).join('');
  const pills = AGENT_WORKFLOW_PRESET_IDS.map((id) => {
    const item = AGENT_WORKFLOW_PRESETS[id];
    const active = id === state.presetId;
    return `<button type="button" class="ap-preset-btn${active ? ' is-active' : ''}" data-ap-action="select-preset" data-ap-preset="${escapeHtml(id)}" role="tab" aria-selected="${active ? 'true' : 'false'}">
      <span class="ap-preset-icon" aria-hidden="true">${escapeHtml(item.icon)}</span>
      <span class="ap-preset-name">${escapeHtml(item.name)}</span>
      <span class="ap-risk ap-risk-${escapeHtml(item.risk.toLowerCase())}">${escapeHtml(item.risk)}</span>
    </button>`;
  }).join('');
  return `
    <div class="ap-presets">
      <select class="ap-preset-select" data-ap-select="preset" aria-label="Choose spatial workflow preset">${options}</select>
      <div class="ap-preset-grid" role="tablist" aria-label="Workflow presets">${pills}</div>
    </div>`;
}

function renderPlanMeta(state) {
  const preset = state.preset;
  return `
    <div class="ap-plan-meta">
      <div class="ap-meta-row">
        <span class="ap-meta-name">${escapeHtml(preset.name)}</span>
        <span class="ap-risk ap-risk-${escapeHtml(preset.risk.toLowerCase())}">${escapeHtml(preset.risk)} RISK</span>
        <span class="ap-meta-pill">${preset.steps.length} protocol commands</span>
        <span class="ap-meta-pill">${preset.undoSteps.length} automatic undo steps</span>
        <span class="ap-meta-pill">${state.stepIndex}/${state.totalSteps} executed</span>
      </div>
      <p class="ap-tagline">${escapeHtml(preset.tagline)}</p>
      <p class="ap-rationale">${escapeHtml(preset.rationale)}</p>
    </div>`;
}

function renderPipeline(state) {
  const preset = state.preset;
  const errorIndex = state.lastError && state.lastError.kind === 'execute' ? state.lastError.stepIndex : -1;
  const items = preset.steps.map((step, index) => {
    const executed = index < state.stepIndex;
    const isNext = index === state.stepIndex && state.canExecute;
    const isError = index === errorIndex && !executed;
    const cls = isError ? 'is-error' : executed ? 'is-done' : isNext ? 'is-next' : 'is-queued';
    const stateLabel = isError ? 'Blocked' : executed ? 'Executed' : isNext ? 'Next' : 'Queued';
    const result = state.results.find((entry) => entry.stepIndex === index);
    return `
      <li class="ap-step ${cls}" data-ap-step="${index}" data-ap-command="${escapeHtml(step.command)}" data-ap-status="${escapeHtml(stateLabel.toLowerCase())}">
        <span class="ap-step-index">${String(index + 1).padStart(2, '0')}</span>
        <div class="ap-step-body">
          <div class="ap-step-top">
            <span class="ap-step-label">${escapeHtml(step.label)}</span>
            <span class="ap-step-state">${escapeHtml(stateLabel)}</span>
          </div>
          <code class="ap-step-cmd">${escapeHtml(step.command)}</code>
          <span class="ap-step-args">${escapeHtml(summarizeArgs(step.args))}</span>
          <div class="ap-step-undo">↩ auto-undo: <code>${escapeHtml(step.undo.command)}</code> · ${escapeHtml(summarizeArgs(step.undo.args))}</div>
          ${result ? `<div class="ap-step-msg">✓ ${escapeHtml(result.message || 'done')}</div>` : ''}
        </div>
      </li>`;
  }).join('');
  return `<ol class="ap-pipeline" data-ap-pipeline>${items}</ol>`;
}

function renderDryRun(state) {
  const preview = state.lastPreview;
  if (!preview) return '';
  const lines = preview.steps.map((step, index) => `
    <li${step.executed ? ' class="is-executed"' : ''}>
      <span class="ap-dryrun-idx">${String(index + 1).padStart(2, '0')}</span>
      <code>${escapeHtml(step.command)}</code>
      <span>${escapeHtml(summarizeArgs(step.args))}</span>
    </li>`).join('');
  const undoChain = preview.undoSteps.map((step) => `<code>${escapeHtml(step.command)}</code>`).join(' ← ');
  return `
    <div class="ap-dryrun" data-ap-dryrun>
      <div class="ap-dryrun-head">
        <span>Dry-run preview</span>
        <span>${preview.stepCount} steps · risk ${escapeHtml(preview.risk)} · ${preview.requiresConfirmation ? 'confirmation gate armed' : 'no confirmation required'}</span>
      </div>
      <ol class="ap-dryrun-list">${lines}</ol>
      <div class="ap-dryrun-undo"><strong>Automatic undo chain (${preview.undoSteps.length}):</strong> ${undoChain}</div>
      <div class="ap-dryrun-note">${escapeHtml(preview.note)}</div>
    </div>`;
}

function renderLog(state) {
  const history = state.history.slice(-8);
  const rows = history.length
    ? history.map((entry) => `
        <div class="ap-log-row${entry.ok ? '' : ' is-fail'}" data-ap-log-action="${escapeHtml(entry.action)}">
          <span class="ap-log-action">${escapeHtml(entry.action)}</span>
          <code>${escapeHtml(entry.command)}</code>
          <span class="ap-log-msg">${escapeHtml(entry.ok ? entry.message : (entry.error || 'failed'))}</span>
        </div>`).join('')
    : '<div class="ap-log-empty">No commands dispatched yet. Preview the plan or execute a step.</div>';
  return `
    <div class="ap-log" data-ap-log>
      <div class="ap-log-head">Dispatch trace <span>${state.worldAttached ? 'SpatialWorld · world.execute live' : 'Simulation mode · no world attached'}</span></div>
      ${rows}
    </div>`;
}

function renderPlannerPanel(state) {
  const preset = state.preset;
  const isHigh = state.requiresConfirmation;
  const confirmClass = state.awaitingConfirmation ? 'ap-confirm' : state.confirmed ? 'ap-confirm ap-confirm-armed' : '';
  let confirmBanner = '';
  if (isHigh && state.awaitingConfirmation) {
    confirmBanner = `<div class="${confirmClass}" role="alert" data-ap-confirm="awaiting">
      <span aria-hidden="true">⚠️</span>
      <span><strong>HIGH-risk confirmation gate.</strong> ${escapeHtml(preset.name)} overrides multiple spatial systems at once. Nothing was dispatched — press <strong>Confirm &amp; Execute All</strong> or <strong>Step Next</strong> again to authorize it, or press <strong>Preview Dry-Run</strong> to inspect every command first.</span>
    </div>`;
  } else if (isHigh && state.confirmed) {
    confirmBanner = `<div class="${confirmClass}" data-ap-confirm="armed">
      <span aria-hidden="true">✅</span><span><strong>HIGH-risk plan confirmed.</strong> The next execute or step action will dispatch to the world.</span>
    </div>`;
  }
  const errorBanner = state.lastError
    ? `<div class="ap-error" role="alert" data-ap-error>${escapeHtml(state.lastError.error || 'Command failed.')}${state.lastError.rolledBack ? ' · executed steps were rolled back.' : ''}</div>`
    : '';
  return `
    <section class="ap-card ap-planner" data-ap-panel="planner" aria-label="Multi-step agent plan builder">
      <div class="ap-card-head">
        <h2 class="ap-card-title">Multi-Step Agent Plan Builder</h2>
        <span class="ap-card-tag">Dry-run · confirmation gate · transactional undo/redo</span>
      </div>
      ${renderPresetSelector(state)}
      ${renderPlanMeta(state)}
      ${renderPipeline(state)}
      ${confirmBanner}
      ${errorBanner}
      <div class="ap-controls">
        <button type="button" class="ap-btn ap-btn-ghost" data-ap-action="preview">Preview Dry-Run</button>
        <button type="button" class="ap-btn ap-btn-primary" data-ap-action="execute-all"${state.canExecute ? '' : ' disabled'}>${isHigh && state.awaitingConfirmation ? 'Confirm HIGH Risk &amp; Execute All' : 'Confirm &amp; Execute All'}</button>
        <button type="button" class="ap-btn" data-ap-action="step-next"${state.canExecute ? '' : ' disabled'}>Step Next</button>
        <button type="button" class="ap-btn ap-btn-mint" data-ap-action="undo"${state.canUndo ? '' : ' disabled'}>Undo Entire Plan</button>
        <button type="button" class="ap-btn" data-ap-action="redo"${state.canRedo ? '' : ' disabled'}>Redo</button>
      </div>
      ${renderDryRun(state)}
      ${renderLog(state)}
    </div>`;
}

function renderWaterfallSvg(selected, allWaterfalls) {
  const WIDTH = 780;
  const PLOT_X = 158;
  const PLOT_W = 560;
  const SCALE_MAX = 600;
  const ticks = [0, 150, 300, 450, 600];
  const parts = [];
  parts.push('<g class="ap-svg-grid">');
  for (const tick of ticks) {
    const x = round2(PLOT_X + (tick / SCALE_MAX) * PLOT_W);
    parts.push(`<line x1="${x}" y1="16" x2="${x}" y2="999" />`);
    parts.push(`<text class="ap-svg-tick" x="${x}" y="11" text-anchor="middle">${tick} ms</text>`);
  }
  parts.push('</g>');
  let y = 36;
  for (const waterfall of allWaterfalls) {
    const active = waterfall.id === selected.id;
    parts.push(`<text class="ap-svg-lane${active ? ' is-active' : ''}" x="6" y="${y + 10}">${escapeHtml(waterfall.shortLabel)} · ${escapeHtml(formatMs(waterfall.totalMs))}</text>`);
    y += 16;
    for (const stage of waterfall.stages) {
      const x = round2(PLOT_X + (stage.startMs / SCALE_MAX) * PLOT_W);
      const barWidth = round2(Math.max(1.6, (stage.ms / SCALE_MAX) * PLOT_W));
      const barClass = `ap-svg-bar ap-sla-fill-${stage.sla}${stage.id === 'tts' ? ' is-tts' : ''}${active ? '' : ' is-dim'}`;
      parts.push(`<rect class="${barClass}" data-ap-svg-profile="${escapeHtml(waterfall.id)}" data-ap-svg-stage="${escapeHtml(stage.id)}" data-ap-sla="${escapeHtml(stage.sla)}" x="${x}" y="${y}" width="${barWidth}" height="14" rx="4"><title>${escapeHtml(waterfall.shortLabel)} · ${escapeHtml(stage.label)} · ${escapeHtml(formatMs(stage.ms))} · ${escapeHtml(stage.sla)}</title></rect>`);
      parts.push(`<text class="ap-svg-ms${active ? '' : ' is-dim'}" x="${round2(x + barWidth + 5)}" y="${y + 11}">${escapeHtml(formatMs(stage.ms))}</text>`);
      y += 22;
    }
    y += 8;
  }
  const height = y + 4;
  return `<svg class="ap-waterfall-svg" data-ap-svg viewBox="0 0 ${WIDTH} ${height}" role="img" aria-label="Voice-to-voice latency Gantt waterfall comparing Online Streaming, Phrase Cache and Offline Airplane Mode on a shared 0 to 600 millisecond scale">${parts.join('')}</svg>`;
}

function renderLatencyPanel(waterfall, allWaterfalls) {
  const tabs = allWaterfalls.map((item) => {
    const active = item.id === waterfall.id;
    return `<button type="button" class="ap-latency-tab${active ? ' is-active' : ''}" data-ap-action="select-latency" data-ap-profile="${escapeHtml(item.id)}" aria-pressed="${active ? 'true' : 'false'}">
      <span class="ap-latency-tab-name">${escapeHtml(item.shortLabel)}</span>
      <span class="ap-latency-tab-ms">${escapeHtml(formatMs(item.totalMs))}</span>
      <span class="ap-sla ap-sla-${escapeHtml(item.sla)}">${escapeHtml(formatSlaLabel(item.sla))}</span>
    </button>`;
  }).join('');

  const comparisons = allWaterfalls.map((item) => {
    const active = item.id === waterfall.id;
    const deltaLabel = item.id === 'ONLINE_STREAMING'
      ? 'baseline cloud path'
      : `${formatMs(Math.abs(item.savingsVsOnlineMs))} faster than online`;
    return `<button type="button" class="ap-compare-card${active ? ' is-active' : ''}" data-ap-action="select-latency" data-ap-profile="${escapeHtml(item.id)}" aria-pressed="${active ? 'true' : 'false'}">
      <span class="ap-compare-name">${escapeHtml(item.shortLabel)}</span>
      <span class="ap-compare-total">${escapeHtml(formatMs(item.totalMs))}</span>
      <span class="ap-compare-meta">Bottleneck ${escapeHtml(item.bottleneck.name)} · ${escapeHtml(formatMs(item.bottleneck.ms))}</span>
      <span class="ap-compare-meta">${escapeHtml(deltaLabel)}</span>
      <span class="ap-sla ap-sla-${escapeHtml(item.sla)}">${escapeHtml(formatSlaLabel(item.sla))}</span>
    </button>`;
  }).join('');

  const stageRows = waterfall.stages.map((stage) => `
    <div class="ap-stage-row${stage.id === 'tts' ? ' ap-stage-tts' : ''}" data-ap-stage="${escapeHtml(stage.id)}" data-ap-stage-ms="${stage.ms}" data-ap-sla="${escapeHtml(stage.sla)}">
      <div class="ap-stage-name">
        <strong>${escapeHtml(stage.label)}${stage.id === 'tts' ? ' · on-device' : ''}</strong>
        <span>${escapeHtml(stage.vendor || stage.detail || '')}</span>
      </div>
      <div class="ap-stage-window">${escapeHtml(formatMs(stage.startMs))} → ${escapeHtml(formatMs(stage.endMs))}</div>
      <div class="ap-stage-ms">${escapeHtml(formatMs(stage.ms))}<span class="ap-stage-share">${stage.sharePct}% · budget ${escapeHtml(formatMs(stage.budgetMs))}</span></div>
      <span class="ap-sla ap-sla-${escapeHtml(stage.sla)}">${escapeHtml(stage.sla)}</span>
      <div class="ap-stage-track"><span class="ap-stage-fill ap-fill-${escapeHtml(stage.sla)}" style="width:${clamp(stage.sharePct, 2, 100)}%"></span></div>
    </div>`).join('');

  return `
    <section class="ap-card ap-latency" data-ap-panel="latency" aria-label="Voice-to-voice latency waterfall inspector">
      <div class="ap-card-head">
        <h2 class="ap-card-title">Voice-to-Voice Latency Waterfall</h2>
        <span class="ap-card-tag">Shared 0–600 ms Gantt · TTFA SLA · bottleneck</span>
      </div>
      <div class="ap-latency-tabs" role="group" aria-label="Latency profiles">${tabs}</div>
      <div class="ap-ttfa">
        <div class="ap-ttfa-left">
          <span class="ap-ttfa-label">Time to First Audio · ${escapeHtml(waterfall.label)}</span>
          <div class="ap-ttfa-value" data-ap-ttfa>${escapeHtml(formatMs(waterfall.totalMs))}</div>
        </div>
        <div class="ap-ttfa-side">
          <span class="ap-sla ap-sla-${escapeHtml(waterfall.sla)}">SLA ${escapeHtml(formatSlaLabel(waterfall.sla))}</span>
          <span class="ap-ttfa-budget">Aggregate budget ${escapeHtml(formatMs(waterfall.budgetMs))} · hard ${escapeHtml(formatMs(waterfall.hardLimitMs))}</span>
          <span class="ap-ttfa-budget">${escapeHtml(waterfall.description)}</span>
        </div>
      </div>
      <div class="ap-bottleneck" data-ap-bottleneck="${escapeHtml(waterfall.bottleneck.id)}">
        <span class="ap-bottleneck-label">Bottleneck stage</span>
        <strong>${escapeHtml(waterfall.bottleneck.name)}</strong>
        <span>${escapeHtml(formatMs(waterfall.bottleneck.ms))} · ${waterfall.bottleneck.sharePct}% of TTFA</span>
      </div>
      <div class="ap-svg-wrap" data-ap-svg-wrap>
        ${renderWaterfallSvg(waterfall, allWaterfalls)}
      </div>
      <div class="ap-stage-list" data-ap-stage-list>
        <div class="ap-stage-row ap-stage-head"><span>Stage</span><span>Window</span><span>Latency</span><span>SLA</span></div>
        ${stageRows}
      </div>
      <div class="ap-compare" data-ap-compare>${comparisons}</div>
      <div class="ap-tts-callout">
        <span class="ap-tts-dot" aria-hidden="true"></span>
        <div><strong>NeuTTS Mini 1 stays on-device:</strong> 47 ms online, 47 ms offline, and a 0.4 ms cache-hit TTS replay. Voice audio never leaves XREAL Aura.</div>
      </div>
      <p class="ap-latency-note">${escapeHtml(waterfall.tagline)}${waterfall.id !== 'ONLINE_STREAMING' ? ` · ${formatMs(Math.abs(waterfall.savingsVsOnlineMs))} faster than online streaming (${waterfall.speedupVsOnline}× speedup).` : ''}</p>
    </section>`;
}

function buildPlannerMarkup(plannerState, selectedWaterfall, allWaterfalls) {
  const presetName = plannerState.preset.name;
  return `
    <section class="ap-demo" data-ap-root data-ap-preset="${escapeHtml(plannerState.presetId)}" data-ap-active-preset="${escapeHtml(plannerState.presetId)}" data-ap-latency-profile="${escapeHtml(selectedWaterfall.id)}">
      <header class="ap-head">
        <div class="ap-head-copy">
          <span class="ap-kicker">Blood Aura · Agentic Spatial OS Lab</span>
          <h1 class="ap-title">Interactive Agentic Multi-Step Planner &amp; Voice-to-Voice Latency Waterfall Inspector</h1>
          <p class="ap-sub">Compose flagship multi-step spatial workflows across the 24-tool Blood Aura protocol, dry-run and confirm HIGH-risk plans, then unwind them with transactional undo/redo — and compare online ChatGPT streaming, NeuTTS phrase cache and 100% offline airplane-mode latency stage by stage.</p>
        </div>
        <div class="ap-badges" aria-label="Highlights">
          <span class="ap-badge">24 spatial tools</span>
          <span class="ap-badge">${escapeHtml(presetName)}</span>
          <span class="ap-badge is-hot">NeuTTS 47 ms</span>
          <span class="ap-badge is-cool">0.4 ms phrase cache</span>
          <span class="ap-badge is-cool">100% offline NLU</span>
        </div>
      </header>
      <div class="ap-grid">
        ${renderPlannerPanel(plannerState)}
        ${renderLatencyPanel(selectedWaterfall, allWaterfalls)}
      </div>
      <footer class="ap-footnote">All 24 Blood Aura protocol tools · NeuTTS Mini 1 on-device voice · live dispatch wired to SpatialWorld when supplied · zero external dependencies.</footer>
    </section>`;
}

/** Render the full widget markup for a session state + latency profile (pure string). */
export function renderAgentPlannerMarkup(plannerState, latencyProfileId = DEFAULT_LATENCY_PROFILE_ID) {
  const selected = computeLatencyWaterfall(latencyProfileId);
  const all = LATENCY_PROFILE_IDS.map((id) => computeLatencyWaterfall(id));
  return buildPlannerMarkup(plannerState, selected, all);
}

/* ═══════════════════════════════════════════════════════════════════════════
   6. Mountable controller
   ═══════════════════════════════════════════════════════════════════════════ */

const mountedInstances = new WeakMap();

/**
 * Mount the Interactive Agentic Multi-Step Planner & Voice-to-Voice Latency
 * Waterfall Inspector into a container element (or selector string).
 * Returns a controller:
 *   { selectPreset, executeAll, stepNext, undo, redo, setLatencyProfile,
 *     getState, preview, confirmPlan, destroy }
 * Returns null when the container cannot be resolved.
 */
export function mountAgentPlannerDemo(containerEl, { world } = {}) {
  const opts = arguments[1] && typeof arguments[1] === 'object' ? arguments[1] : {};
  let target = containerEl;
  if (typeof target === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try {
      target = document.querySelector(target);
    } catch {
      target = null;
    }
  }
  if (!target || typeof target !== 'object') return null;
  if (!('innerHTML' in target) && typeof target.appendChild !== 'function') return null;

  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  ensureAgentPlannerStyles(doc);

  const previous = mountedInstances.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try {
      previous.destroy();
    } catch {
      // Ignore a stale instance teardown failure and remount cleanly.
    }
  }

  const requestedPreset = getWorkflowPreset(opts.presetId) ? opts.presetId : DEFAULT_WORKFLOW_ID;
  const session = createPlannerSession(world, { presetId: requestedPreset });
  let latencyProfileId = LATENCY_PROFILES[opts.latencyProfileId] ? opts.latencyProfileId : DEFAULT_LATENCY_PROFILE_ID;
  let destroyed = false;

  function render() {
    if (destroyed) return;
    const plannerState = session.getState();
    const selected = computeLatencyWaterfall(latencyProfileId);
    const all = LATENCY_PROFILE_IDS.map((id) => computeLatencyWaterfall(id));
    target.innerHTML = buildPlannerMarkup(plannerState, selected, all);
  }

  function combinedState() {
    const plannerState = session.getState();
    const selected = computeLatencyWaterfall(latencyProfileId);
    return {
      ...plannerState,
      latencyProfileId,
      latency: selected,
      waterfall: selected,
      latencyProfiles: LATENCY_PROFILE_IDS.map((id) => {
        const item = computeLatencyWaterfall(id);
        return { id, label: item.label, shortLabel: item.shortLabel, totalMs: item.totalMs, sla: item.sla, bottleneck: item.bottleneck };
      }),
    };
  }

  function handleClick(event) {
    if (destroyed) return;
    const rawTarget = event && event.target;
    const trigger = rawTarget && typeof rawTarget.closest === 'function' ? rawTarget.closest('[data-ap-action]') : null;
    if (!trigger) return;
    const action = trigger.getAttribute('data-ap-action');
    if (!action) return;
    if (action === 'select-preset') {
      const id = trigger.getAttribute('data-ap-preset');
      if (id) controller.selectPreset(id);
    } else if (action === 'select-latency') {
      const id = trigger.getAttribute('data-ap-profile');
      if (id) controller.setLatencyProfile(id);
    } else if (action === 'preview') {
      controller.preview();
    } else if (action === 'execute-all') {
      const state = session.getState();
      const confirm = state.requiresConfirmation && state.awaitingConfirmation;
      controller.executeAll(confirm ? { confirm: true } : {});
    } else if (action === 'step-next') {
      const state = session.getState();
      const confirm = state.requiresConfirmation && state.awaitingConfirmation;
      controller.stepNext(confirm ? { confirm: true } : {});
    } else if (action === 'undo') {
      controller.undo();
    } else if (action === 'redo') {
      controller.redo();
    } else if (action === 'confirm-plan') {
      controller.confirmPlan();
    }
  }

  function handleChange(event) {
    if (destroyed) return;
    const rawTarget = event && event.target;
    if (!rawTarget || typeof rawTarget.getAttribute !== 'function') return;
    const select = rawTarget.getAttribute('data-ap-select');
    if (!select) return;
    const value = 'value' in rawTarget && rawTarget.value != null ? rawTarget.value : rawTarget.getAttribute('data-ap-value');
    if (!value) return;
    if (select === 'preset') controller.selectPreset(value);
    else if (select === 'latency') controller.setLatencyProfile(value);
  }

  const controller = {
    selectPreset(id) {
      if (destroyed) return null;
      const state = session.selectPreset(id);
      render();
      return state;
    },
    executeAll(options = {}) {
      if (destroyed) return null;
      const result = session.executeAll(options);
      render();
      return result;
    },
    stepNext(options = {}) {
      if (destroyed) return null;
      const result = session.stepNext(options);
      render();
      return result;
    },
    undo() {
      if (destroyed) return null;
      const result = session.undo();
      render();
      return result;
    },
    redo() {
      if (destroyed) return null;
      const result = session.redo();
      render();
      return result;
    },
    preview() {
      if (destroyed) return null;
      const result = session.preview();
      render();
      return result;
    },
    confirmPlan() {
      if (destroyed) return null;
      const result = session.confirmPlan();
      render();
      return result;
    },
    setLatencyProfile(id) {
      if (destroyed) return null;
      const waterfall = computeLatencyWaterfall(id);
      latencyProfileId = waterfall.id;
      render();
      return waterfall;
    },
    getState() {
      if (destroyed) return null;
      return combinedState();
    },
    destroy() {
      if (destroyed) return;
      destroyed = true;
      if (typeof target.removeEventListener === 'function') {
        target.removeEventListener('click', handleClick);
        target.removeEventListener('change', handleChange);
      }
      target.innerHTML = '';
      if (mountedInstances.get(target) === controller) mountedInstances.delete(target);
    },
  };

  if (typeof target.addEventListener === 'function') {
    target.addEventListener('click', handleClick);
    target.addEventListener('change', handleChange);
  }
  mountedInstances.set(target, controller);
  render();
  return controller;
}

export default mountAgentPlannerDemo;
