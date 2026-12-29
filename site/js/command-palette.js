// Blood Aura — Cmd+K / Ctrl+K Spatial Spotlight Command Palette.
//
// Standalone, zero-dependency ES module for the Blood Aura web experience.
// No DOM access happens at module import time, so every pure fuzzy-search,
// catalog, markup and ranking helper can be imported directly in Node tests
// and headless hosts.
//
// Pure exports:
//   PALETTE_GROUPS, PALETTE_GROUP_ORDER, MAX_RECENT_ACTIONS,
//   COMMAND_PALETTE_STYLE_ID, COMMAND_PALETTE_CSS,
//   normalizePaletteText, scoreFuzzyMatch, buildDefaultPaletteItems,
//   searchPaletteItems, groupPaletteResults, buildCommandPaletteMarkup,
//   isTypingTarget, ensureCommandPaletteStyles.
//
// Interactive mount:
//   `mountCommandPalette({ document, window, container, items, onAction, ... })`
//   returns { open, close, toggle, isOpen, setQuery, selectIndex,
//             executeActive, getState, destroy }.

const BASE_ID = 'blood-aura-command-palette';
const STORAGE_KEY = 'blood-aura:command-palette:recent';

export const MAX_RECENT_ACTIONS = 6;

export const PALETTE_GROUPS = Object.freeze({
  MODES: 'Spatial Modes',
  WORLDS: 'Blood XR 12 Worlds',
  VOICE: 'Voice Commands',
  LABS: 'Interactive Labs',
  PAGES: 'Pages & Docs',
});

export const PALETTE_GROUP_ORDER = Object.freeze([
  PALETTE_GROUPS.MODES,
  PALETTE_GROUPS.WORLDS,
  PALETTE_GROUPS.VOICE,
  PALETTE_GROUPS.LABS,
  PALETTE_GROUPS.PAGES,
]);

const GITHUB_REPO = 'https://github.com/nearbycoder/blood-aura';
const BLOOD_XR_REPO = 'https://github.com/nearbycoder/blood-xr';

/* ── 1. Text normalization, escaping & fuzzy scoring ─────────────────────── */

/** Normalizes user-facing text for case/diacritic/whitespace-insensitive search. */
export function normalizePaletteText(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[’‘]/g, "'")
    .replace(/[“”]/g, '"')
    .replace(/\s+/g, ' ')
    .trim();
}

const escapeHtml = (value) =>
  String(value ?? '').replace(/[&<>"']/g, (ch) => {
    switch (ch) {
      case '&':
        return '&amp;';
      case '<':
        return '&lt;';
      case '>':
        return '&gt;';
      case '"':
        return '&quot;';
      default:
        return '&#39;';
    }
  });

const escapeAttr = escapeHtml;
const clampNumber = (value, min, max) => Math.min(max, Math.max(min, value));
const roundScore = (value) => Math.round(value * 100) / 100;

function isSubsequence(needle, haystack) {
  if (!needle) return true;
  let index = 0;
  for (let i = 0; i < haystack.length && index < needle.length; i += 1) {
    if (haystack[i] === needle[index]) index += 1;
  }
  return index === needle.length;
}

function wordList(raw) {
  return String(raw ?? '')
    .split(/[^A-Za-z0-9]+/)
    .filter(Boolean);
}

/**
 * Builds the boundary-acronym variants for a target string.
 * - initials: first letter of every word (`TrackIR Demo` → `td`)
 * - boundaryCaps: first letter plus every uppercase letter/digit in each word
 *   (`IMAX Cinema` → `imaxc`; `TrackIR Demo` → `tird`)
 */
function acronymVariants(rawTarget) {
  const words = wordList(rawTarget);
  if (!words.length) return { initials: '', boundaryCaps: '' };
  let initials = '';
  let boundaryCaps = '';
  for (const word of words) {
    initials += word[0].toLowerCase();
    for (let i = 0; i < word.length; i += 1) {
      if (i === 0 || /[A-Z0-9]/.test(word[i])) boundaryCaps += word[i].toLowerCase();
    }
  }
  return { initials, boundaryCaps };
}

function scoreAcronym(query, rawTarget) {
  if (query.length < 2 || /\s/.test(query)) return 0;
  const { initials, boundaryCaps } = acronymVariants(rawTarget);
  if (!initials && !boundaryCaps) return 0;

  if (initials === query) return 744;
  if (initials.startsWith(query)) {
    return 692 + Math.round((query.length / Math.max(1, initials.length)) * 32);
  }
  if (boundaryCaps === query) return 722;
  if (boundaryCaps.startsWith(query)) {
    return 682 + Math.round((query.length / Math.max(1, boundaryCaps.length)) * 30);
  }
  if (boundaryCaps.length >= query.length && isSubsequence(query, boundaryCaps)) {
    let queryIndex = 0;
    let prev = -2;
    let gaps = 0;
    for (let i = 0; i < boundaryCaps.length && queryIndex < query.length; i += 1) {
      if (boundaryCaps[i] !== query[queryIndex]) continue;
      if (prev >= 0 && i !== prev + 1) gaps += 1;
      prev = i;
      queryIndex += 1;
    }
    if (queryIndex === query.length) {
      const coverage = query.length / boundaryCaps.length;
      return Math.max(1, Math.round(604 + coverage * 60 - gaps * 9));
    }
  }
  return 0;
}

function scoreSubsequence(query, lowerTarget, rawTarget) {
  if (!query || query.length > lowerTarget.length) return 0;
  let queryIndex = 0;
  let prev = -2;
  let run = 0;
  let bonusSum = 0;
  let first = -1;
  let last = -1;

  for (let i = 0; i < lowerTarget.length && queryIndex < query.length; i += 1) {
    if (lowerTarget[i] !== query[queryIndex]) continue;
    if (first < 0) first = i;
    let bonus = 10;
    const atWordBoundary = i === 0 || /[^a-z0-9]/.test(lowerTarget[i - 1]);
    if (atWordBoundary) bonus += 34;
    if (i === prev + 1) {
      run += 1;
      bonus += 16 + Math.min(run, 4) * 5;
    } else {
      run = 0;
    }
    if (rawTarget[i] && /[A-Z]/.test(rawTarget[i])) bonus += 12;
    bonusSum += bonus;
    prev = i;
    last = i;
    queryIndex += 1;
  }

  if (queryIndex < query.length) return 0;
  const span = last - first + 1;
  const compact = query.length / Math.max(1, span);
  const density = query.length / Math.max(1, lowerTarget.length);
  const startPenalty = Math.min(90, first * 1.2);
  const score = 275 + bonusSum + compact * 55 + density * 35 - startPenalty;
  return Math.round(clampNumber(score, 1, 665));
}

/** Scores one normalized query token/string against a single target string. */
function scoreSingleToken(query, rawTarget) {
  if (!query) return 0;
  const raw = String(rawTarget ?? '');
  if (!raw) return 0;
  const cleanRaw = raw.normalize('NFD').replace(/[\u0300-\u036f]/g, '');
  const target = cleanRaw.toLowerCase().replace(/[’‘]/g, "'").replace(/[“”]/g, '"').replace(/\s+/g, ' ').trim();
  if (!target) return 0;

  // 1. Exact match.
  if (target === query) return 1000;

  // 2. Whole-target prefix match.
  if (target.startsWith(query)) {
    return 840 + Math.round((query.length / Math.max(1, target.length)) * 70);
  }

  // 3. Word-boundary token matches (exact word then word prefix).
  const words = target.split(/[^a-z0-9]+/).filter(Boolean);
  let bestWordPrefix = 0;
  for (const word of words) {
    if (word === query) return 782 + Math.min(30, query.length * 4);
    if (word.startsWith(query)) {
      bestWordPrefix = Math.max(bestWordPrefix, 724 + Math.round((query.length / Math.max(1, word.length)) * 38));
    }
  }
  if (bestWordPrefix > 0) return bestWordPrefix;

  // 4. Word-boundary acronym matches (`td` → `TrackIR Demo`, `imx` → `IMAX Cinema`).
  const acronym = scoreAcronym(query, cleanRaw);

  // 5. Ordered subsequence match with boundary / consecutive bonuses.
  const subsequence = scoreSubsequence(query, target, cleanRaw);

  return Math.max(acronym, subsequence);
}

function scoreTextQuery(normalizedQuery, rawTarget) {
  if (!normalizedQuery) return 0;
  const phrase = scoreSingleToken(normalizedQuery, rawTarget);
  const tokens = normalizedQuery.split(' ').filter(Boolean);
  if (tokens.length <= 1) return phrase;

  let total = 0;
  let allMatch = true;
  for (const token of tokens) {
    const tokenScore = scoreSingleToken(token, rawTarget);
    if (!tokenScore) {
      allMatch = false;
      break;
    }
    total += tokenScore;
  }
  if (!allMatch) return phrase;
  const average = total / tokens.length;
  const combined = Math.min(930, average + 25 + tokens.length * 4);
  return Math.max(phrase, Math.round(combined));
}

/**
 * Pure fuzzy matcher used for palette ranking.
 *
 * Supports:
 *  - exact matches (1000)
 *  - prefix matches (`arc` → `Arcade`)
 *  - word-boundary token matches and acronym matches
 *    (`td` → `TrackIR Demo`, `imx` → `IMAX Cinema`)
 *  - ordered subsequence matches with boundary/consecutive bonuses
 *  - keyword boosts when `target` is an item object with `keywords`
 *
 * @param {string} query
 * @param {string|string[]|object} target A plain string, list of strings, or
 *   item-like object ({ title, label, keywords, subtitle, description, id, ... }).
 * @returns {number} Match score (0 = no match; higher is better).
 */
export function scoreFuzzyMatch(query, target) {
  const normalizedQuery = normalizePaletteText(query);
  if (!normalizedQuery) return 0;

  if (Array.isArray(target)) {
    let best = 0;
    for (const entry of target) {
      const score = scoreFuzzyMatch(query, entry);
      if (score > best) best = score;
    }
    return best;
  }

  if (target && typeof target === 'object') {
    let primary = 0;
    for (const field of [target.title, target.label, target.name, target.text]) {
      if (typeof field !== 'string' || !field.trim()) continue;
      const score = scoreTextQuery(normalizedQuery, field);
      if (score > primary) primary = score;
    }

    let keywordBest = 0;
    const keywords = Array.isArray(target.keywords)
      ? target.keywords
      : typeof target.keywords === 'string'
        ? [target.keywords]
        : [];
    for (const keyword of keywords) {
      if (typeof keyword !== 'string' || !keyword.trim()) continue;
      const score = scoreTextQuery(normalizedQuery, keyword);
      if (score > keywordBest) keywordBest = score;
    }
    let keywordScore = 0;
    if (keywordBest > 0) {
      keywordScore = keywordBest * 0.72;
      // Keyword boost: exact/prefix/acronym-quality keyword hits get a small lift,
      // but a title word match still outranks a keyword-only hit.
      if (keywordBest >= 700) keywordScore += 45;
    }

    let secondary = 0;
    for (const field of [target.subtitle, target.description, target.blurb, target.group, target.groupLabel]) {
      if (typeof field !== 'string' || !field.trim()) continue;
      const score = scoreTextQuery(normalizedQuery, field);
      if (score > secondary) secondary = score;
    }
    const secondaryScore = secondary > 0 ? secondary * 0.36 : 0;

    let metaBest = 0;
    for (const field of [target.id, target.href, target.url, target.command, target.tab, target.modeId, target.worldId]) {
      if (typeof field !== 'string' || !field.trim()) continue;
      const score = scoreTextQuery(normalizedQuery, field.replace(/[-_/]+/g, ' '));
      if (score > metaBest) metaBest = score;
    }
    const metaScore = metaBest > 0 ? metaBest * 0.58 : 0;

    return Math.max(primary, keywordScore, secondaryScore, metaScore);
  }

  return scoreTextQuery(normalizedQuery, target);
}

/* ── 2. Default curated actionable catalog (60+ items, 5 groups) ─────────── */

const MODE_DEFS = [
  {
    id: 'mode-everyday-horizon',
    title: 'Everyday Horizon',
    modeId: 'command_center',
    subtitle: 'Spatial mode · balanced 90 Hz panoramic arc for every app',
    keywords: ['Everyday Horizon', 'Command Center', 'command_center', 'mode', 'panoramic', 'productivity', '90 Hz', 'dimming 2'],
    glyph: 'EH',
  },
  {
    id: 'mode-studio-focus',
    title: 'Studio Focus',
    modeId: 'focus_pod',
    subtitle: 'Spatial mode · single primary panel with distraction dimming',
    keywords: ['Studio Focus', 'Focus Pod', 'focus_pod', 'mode', 'deep work', 'single panel', 'dimming 3'],
    glyph: 'SF',
  },
  {
    id: 'mode-imax-cinema',
    title: 'IMAX Cinema',
    modeId: 'imax_cinema',
    subtitle: 'Spatial mode · 42° curved hero screen, 90 Hz, level-5 blackout',
    keywords: ['IMAX Cinema', 'imax_cinema', 'mode', 'theater', 'cinema', 'curved', 'blackout', 'dimming 5', 'movie'],
    glyph: 'IM',
  },
  {
    id: 'mode-hyper-gaming',
    title: 'Hyper Gaming',
    modeId: 'hyper_gaming',
    subtitle: 'Spatial mode · 120 Hz low-latency cockpit with DP-In HUD',
    keywords: ['Hyper Gaming', 'hyper_gaming', 'mode', 'gaming', '120 Hz', 'X1S', 'DP-In', 'console', 'gamepad'],
    glyph: 'HG',
  },
  {
    id: 'mode-zen-ambient',
    title: 'Zen Ambient',
    modeId: 'spatial_party',
    subtitle: 'Spatial mode · calm mixed-reality passthrough with Blood XR worlds',
    keywords: ['Zen Ambient', 'Spatial Sandbox', 'spatial_party', 'mode', 'zen', 'ambient', 'passthrough', 'relax', 'sandbox'],
    glyph: 'ZA',
  },
];

const WORLD_DEFS = [
  { id: 'blood-aura', title: 'Blood Aura Stage', category: 'OS Stage', tagline: 'Orbital stage where every Blood XR world launches', keywords: ['os stage', 'stage', 'foyer', 'pedestals', 'voice orb'] },
  { id: 'aura-pulse', title: 'Aura Pulse', category: 'Arcade', tagline: 'Neon orb rhythm arcade locked at 120 Hz', keywords: ['rhythm', 'neon', 'orbs', 'arcade', 'combo', '120 Hz'] },
  { id: 'aura-cinema', title: 'Aura Cinema', category: 'Cinema', tagline: '42° curved IMAX canvas dimmed to blackout', keywords: ['cinema', 'imax', 'curved', 'theater', 'movie', '90 Hz'] },
  { id: 'aura-zen', title: 'Aura Zen', category: 'Meditation', tagline: 'Bare-hand box breathing over a koi pond', keywords: ['zen', 'meditation', 'koi', 'breathing', 'relax', 'passthrough'] },
  { id: 'aura-solar', title: 'Aura Solar', category: 'Education', tagline: 'Eight-planet orrery you can grab and tilt', keywords: ['solar', 'planets', 'orrery', 'education', 'space', 'science'] },
  { id: 'aura-beats', title: 'Aura Beats', category: 'Music', tagline: '32-pad spatial beat deck at 120 Hz', keywords: ['beats', 'music', 'drum pads', 'rhythm', '120 Hz', 'waveform'] },
  { id: 'aura-whiteboard', title: 'Aura Whiteboard', category: 'Creative', tagline: 'Infinite mid-air canvas with prism-ink ribbons', keywords: ['whiteboard', 'creative', 'canvas', 'draw', 'notes', 'prism'] },
  { id: 'aura-tabletop', title: 'Aura Tabletop', category: 'Tabletop', tagline: '8×8 tabletop world with bare-hand dice', keywords: ['tabletop', 'board', 'chess', 'dice', 'pieces', 'strategy'] },
  { id: 'aura-cyberdeck', title: 'Aura Cyber Deck', category: 'Telemetry', tagline: 'Operations deck of live telemetry pillars at 120 Hz', keywords: ['cyberdeck', 'telemetry', 'operations', 'pillars', 'systems', '120 Hz'] },
  { id: 'aura-earth', title: 'Aura Earth Globe', category: 'Earth & Science', tagline: 'Interactive 90 Hz holographic globe with city beacons and orbital satellites', keywords: ['earth', 'globe', 'world', 'geography', 'satellites', 'cities', '90 Hz'] },
  { id: 'aura-synth', title: 'Aura Synth Modular', category: 'Music', tagline: '120 Hz spatial modular synthesizer with patch cables and oscilloscope', keywords: ['synth', 'modular', 'music', 'synthesizer', 'patch cables', 'oscilloscope', '120 Hz'] },
  { id: 'aura-studio3d', title: 'Aura Studio 3D', category: 'Creative', tagline: 'Spatial voxel and CAD turntable sculptor with symmetry mirror', keywords: ['studio', '3d', 'voxel', 'cad', 'sculpt', 'turntable', 'creative', '120 Hz'] },
];

const VOICE_COMMAND_EXAMPLES = [
  { name: 'open_app', category: 'windows', example: 'Open Discord on a floating panel', keywords: ['launch app', 'open spotify', 'new panel'] },
  { name: 'close_app', category: 'windows', example: 'Close all unpinned windows', keywords: ['close panel', 'dismiss', 'clear stage'] },
  { name: 'focus_window', category: 'windows', example: 'Focus Blood Hunt', keywords: ['bring to front', 'center panel', 'sweet spot'] },
  { name: 'arrange_workspace', category: 'layout', example: 'Arrange all apps in a 360 carousel ring', keywords: ['layout', 'tidy', 'panoramic arc', 'gaming cockpit', 'tiered wall'] },
  { name: 'move_resize_window', category: 'windows', example: 'Move Spotify closer and curve it to 30 degrees', keywords: ['resize', 'scale', 'depth', 'curvature'] },
  { name: 'pin_window', category: 'windows', example: 'Pin YouTube Cinema to the room', keywords: ['anchor', '6DoF', 'head HUD', 'unpin'] },
  { name: 'switch_mode', category: 'workspace', example: 'Switch to IMAX Cinema and dim lenses to 5', keywords: ['mode', 'preset', 'cinema', 'gaming', 'focus pod'] },
  { name: 'set_electrochromic_dimming', category: 'hardware', example: 'Set electrochromic dimming to level 3', keywords: ['dim', 'lens tint', 'blackout', 'passthrough', 'auto dim'] },
  { name: 'set_refresh_rate', category: 'hardware', example: 'Set refresh rate to 120 Hz', keywords: ['72 Hz', '90 Hz', '120 Hz', 'refresh', 'display'] },
  { name: 'set_display_brightness', category: 'hardware', example: 'Set display brightness to 85 percent', keywords: ['micro OLED', 'nits', 'luminance', 'brightness'] },
  { name: 'media_control', category: 'media', example: 'Pause the movie and turn on spatial subtitles', keywords: ['play', 'pause', 'seek', 'subtitles', 'ambient glow', 'theater curvature'] },
  { name: 'audio_control', category: 'audio', example: 'Set spatial audio volume to 60 percent', keywords: ['volume', 'mute', 'bose', 'equalizer', 'EQ', 'spatial audio'] },
  { name: 'launch_blood_xr_world', category: 'blood_xr', example: 'Launch Blood Hunt world in full space', keywords: ['blood xr', 'enter world', 'start game', 'immersive'] },
  { name: 'mutate_xr_scene', category: 'blood_xr', example: 'Make the scene a crimson nebula', keywords: ['scene', 'lighting', 'accent glow', 'backdrop', 'geometry', 'widgets'] },
  { name: 'gaming_profile', category: 'gaming', example: 'Enable hyper gaming mode with low latency HUD', keywords: ['gaming', 'X1S mode', 'gamepad', 'HUD', 'DP-In', '120 Hz'] },
  { name: 'set_voice_persona', category: 'voice', example: 'Switch voice to Amelia', keywords: ['NeuTTS', 'speaker', 'voice persona', 'language', 'accent'] },
  { name: 'start_voice_clone', category: 'voice', example: 'Clone my voice as Midnight', keywords: ['voice clone', 'record sample', '.mtv', 'NeuTTS', '5-8 seconds'] },
  { name: 'save_workspace_snapshot', category: 'workspace', example: 'Save this workspace as Cinema Night', keywords: ['snapshot', 'save layout', 'named space', 'workspace'] },
  { name: 'load_workspace_snapshot', category: 'workspace', example: 'Load workspace Cinema Night', keywords: ['restore layout', 'recall snapshot', 'workspace'] },
  { name: 'recenter_space', category: 'hardware', example: 'Recenter my space', keywords: ['recenter', 'origin', 'head orientation', 'reset view'] },
  { name: 'toggle_hand_rays', category: 'input', example: 'Turn hand rays on', keywords: ['hand tracking', 'pinch sensitivity', 'palm radial menu', 'puck touchpad'] },
  { name: 'customize_theme', category: 'ui', example: 'Change theme to Prism Cyan', keywords: ['theme', 'glass UI', 'chrome opacity', 'glow intensity'] },
  { name: 'list_open_windows', category: 'windows', example: 'List open windows', keywords: ['inventory', 'panels', 'telemetry', 'what is open'] },
  { name: 'capture_spatial_moment', category: 'hardware', example: 'Capture a spatial moment screenshot', keywords: ['screenshot', 'record clip', 'camera', 'privacy LED'] },
];

const LAB_DEFS = [
  { id: 'imax-cinema-lab', title: 'IMAX Cinema Lab', tab: 'cinema', href: './index.html?tab=cinema#labs', subtitle: 'Bend a 300" theater screen, EQ and stereo tuning', keywords: ['imax', 'cinema', 'labs hub', 'curvature', '3D SBS', 'bose 7.1.4'] },
  { id: 'hyper-gaming-lab', title: '120Hz Hyper Gaming Lab', tab: 'gaming', href: './index.html?tab=gaming#labs', subtitle: 'Motion clarity, DP-In consoles and crosshair HUD', keywords: ['gaming', '120 Hz', 'labs hub', 'DP-In', 'crosshair', 'latency'] },
  { id: 'gesture-lab', title: 'Bare-Hand Gesture Lab', tab: 'gestures', href: './index.html?tab=gestures#gestures', subtitle: '26-joint hand skeleton and Compute Puck laser modes', keywords: ['gesture', 'hands', 'pinch', 'puck', 'labs hub', 'skeleton'] },
  { id: 'voice-studio-audition', title: 'Voice Studio — Audition', tab: 'audition', href: './index.html?tab=audition#voice-studio', subtitle: 'Audition 22 NeuTTS Mini 1 voices across 9 languages', keywords: ['voice', 'neutts', 'tts', 'audition', 'labs hub', '24 kHz'] },
  { id: 'voice-studio-clone', title: 'Voice Studio — Clone in 6 Seconds', tab: 'clone', href: './index.html?tab=clone#voice-studio', subtitle: '5–8 second local voice cloning pipeline (.mtv)', keywords: ['voice clone', 'clone', 'neutts', 'labs hub', 'mtv'] },
  { id: 'voice-studio-pkce', title: 'OpenAI PKCE Handshake', tab: 'pkce', href: './index.html?tab=pkce#voice-studio', subtitle: 'RFC 7636 S256 OAuth flow with no API keys', keywords: ['openai', 'pkce', 'oauth', 's256', 'voice studio', 'labs hub'] },
  { id: 'architecture-explorer', title: 'Architecture Explorer', tab: 'layers', href: './index.html?tab=layers#architecture', subtitle: 'Six transparent hardware and software layers', keywords: ['architecture', 'layers', 'stack', 'labs hub', 'explorer'] },
  { id: 'protocol-explorer', title: '24-Tool Protocol Explorer', tab: 'protocol', href: './index.html?tab=protocol#architecture', subtitle: 'Inspect OpenAI JSON schemas and execute live tools', keywords: ['protocol', 'tools', 'json schema', 'openai', 'function calling', 'labs hub'] },
  { id: 'spatial-audio-lab', title: 'Spatial Audio & Bose EQ Lab', tab: 'audio', href: './index.html?tab=audio#labs', subtitle: 'Open-ear Bose EQ curves, room impulses and 7.1.4', keywords: ['audio', 'bose', 'eq', 'spatial audio', 'labs hub', 'sound'] },
  { id: 'compare-battery-lab', title: 'Compare & Battery Calculator', tab: 'battery', href: './index.html?tab=battery#compare', subtitle: 'Head-to-head comparison and 34.84 Wh runtime math', keywords: ['compare', 'battery', 'runtime', '34.84 Wh', 'faq', 'labs hub'] },
  { id: 'agent-planner-lab', title: 'Agentic Workflow Planner', tab: 'agent-planner', href: './index.html?tab=agent-planner#labs', subtitle: 'Multi-step voice workflow waterfall and rollback', keywords: ['agent', 'planner', 'workflow', 'latency', 'labs hub'] },
  { id: 'trackir-demo', title: 'TrackIR Demo', tab: 'trackir', href: './index.html?tab=trackir#labs', subtitle: '6DoF sim-racing cockpit and telemetry lab', keywords: ['trackir', '6dof', 'sim racing', 'cockpit', 'telemetry', 'labs hub'] },
  { id: 'retro-crt-lab', title: 'Retro CRT Lab', tab: 'retro-crt', href: './index.html?tab=retro-crt#labs', subtitle: 'Scanlines, phosphor glow and 120 Hz BFI', keywords: ['retro', 'crt', 'scanlines', 'arcade', 'labs hub'] },
  { id: 'watch-party-lab', title: 'Watch Party Sync Lab', tab: 'watch-party', href: './index.html?tab=watch-party#labs', subtitle: 'Synchronized playback and spatial audio rooms', keywords: ['watch party', 'sync', 'movie night', 'labs hub'] },
  { id: 'smarthome-lab', title: 'Smart Home 6DoF Calibration', tab: 'smarthome', href: './index.html?tab=smarthome#labs', subtitle: 'Room anchors, device control and optical calibration', keywords: ['smart home', 'calibration', '6dof', 'optics', 'labs hub'] },
  { id: 'multimonitor-lab', title: 'Multi-Monitor Desk Demo', tab: 'multimonitor', href: './index.html?tab=multimonitor#labs', subtitle: 'Remote desktop and multi-display spatial desk', keywords: ['multi monitor', 'desk', 'remote desktop', 'productivity', 'labs hub'] },
  { id: 'dev-cockpit-lab', title: 'Developer Cockpit', tab: 'dev-cockpit', href: './index.html?tab=dev-cockpit#labs', subtitle: 'Spatial terminal, diff viewer and PR prompter', keywords: ['dev', 'developer', 'terminal', 'diff', 'git', 'labs hub'] },
  { id: 'perf-monitor-lab', title: 'Performance Monitor', tab: 'perf-monitor', href: './index.html?tab=perf-monitor#labs', subtitle: 'Live frame timing, X1S budget and thermals', keywords: ['performance', 'fps', 'frame', 'latency', 'labs hub'] },
  { id: 'interpreter-lab', title: '9-Language Live Interpreter', tab: 'interpreter', href: './index.html?tab=interpreter#labs', subtitle: 'Real-time speech translation and offline NLU', keywords: ['interpreter', 'translate', 'languages', 'travel', 'labs hub'] },
  { id: 'travel-mode-lab', title: 'Travel Mode Stabilizer', tab: 'travel', href: './index.html?tab=travel#labs', subtitle: 'Flight horizon lock and turbulence filtering', keywords: ['travel', 'airplane', 'flight', 'stabilizer', 'labs hub'] },
  { id: 'globe-earth', title: 'Globe Earth Lab', tab: 'globe-earth', href: './index.html#lab=globe-earth', subtitle: 'Interactive WebXR Earth globe with city beacons and satellite orbits', keywords: ['webxr', 'globe', 'globe earth', 'earth', 'planet', 'geography', 'cities', 'satellites', 'labs hub'] },
  { id: 'modular-synth', title: 'Modular Synth Lab', tab: 'modular-synth', href: './index.html#lab=modular-synth', subtitle: 'Interactive WebXR modular synthesizer with patch cables and oscilloscope', keywords: ['webxr', 'modular', 'modular synth', 'synth', 'synthesizer', 'patch cables', 'oscilloscope', 'music', 'labs hub'] },
  { id: 'voxel-sculpt', title: 'Voxel Sculpt Lab', tab: 'voxel-sculpt', href: './index.html#lab=voxel-sculpt', subtitle: 'Interactive WebXR voxel sculptor with symmetry mirror and turntable', keywords: ['webxr', 'voxel', 'voxel sculpt', 'sculpt', 'sculpture', 'cad', 'turntable', '3d', 'labs hub'] },
  { id: 'mindmap-notes', title: 'Mindmap Notes Lab', tab: 'mindmap-notes', href: './index.html#lab=mindmap-notes', subtitle: 'Interactive WebXR mind map and spatial notes canvas', keywords: ['webxr', 'mindmap', 'mindmap notes', 'mind map', 'notes', 'markdown', 'knowledge graph', 'productivity', 'labs hub'] },
  { id: 'copresence-room', title: 'Copresence Room Lab', tab: 'copresence-room', href: './index.html#lab=copresence-room', subtitle: 'Interactive WebXR shared room with avatars and multi-user presence', keywords: ['webxr', 'copresence', 'copresence room', 'co-presence', 'shared space', 'multiplayer', 'avatars', 'collaboration', 'labs hub'] },
  { id: 'perf-profiler', title: 'Perf Profiler Lab', tab: 'perf-profiler', href: './index.html#lab=perf-profiler', subtitle: 'Interactive WebXR frame-time, FPS and renderer profiler', keywords: ['webxr', 'perf', 'perf profiler', 'performance', 'profiler', 'frame timing', 'fps', 'telemetry', '120 Hz', 'labs hub'] },
];

const PAGE_DEFS = [
  { id: 'page-simulator', title: 'Simulator', href: './index.html#playground', subtitle: 'Live spatial simulator with 24 voice tools', keywords: ['simulator', 'playground', 'live demo', 'stage', 'spatial os'], actionType: 'simulator', glyph: '▶' },
  { id: 'page-arcade', title: 'Playable XR Arcade', href: './arcade.html', subtitle: '12 compiled Blood XR WASM worlds — playable in browser', keywords: ['arcade', 'playable', 'wasm', 'blood xr', '12 worlds', 'games'], actionType: 'page', glyph: '12' },
  { id: 'page-remote', title: 'Compute Puck Remote', href: './remote.html', subtitle: 'LAN remote control for the XREAL Aura Compute Puck', keywords: ['remote', 'compute puck', 'lan', 'controller', 'pairing'], actionType: 'page', glyph: 'RC' },
  { id: 'page-docs', title: 'Architecture Docs', href: './docs.html', subtitle: 'Interactive architecture, protocol and operator guides', keywords: ['docs', 'documentation', 'architecture', 'protocol', 'guides', 'manual'], actionType: 'page', glyph: 'DC' },
  { id: 'page-github', title: 'GitHub Repo', href: GITHUB_REPO, external: true, subtitle: 'nearbycoder/blood-aura — MIT open source', keywords: ['github', 'repo', 'source', 'repository', 'mit', 'open source', 'clone'], actionType: 'link', glyph: 'GH' },
  { id: 'page-protocol-json', title: 'Protocol JSON · 24 Tools', href: './assets/aura_commands.json', external: false, subtitle: 'Download the OpenAI-compatible spatial tool schemas', keywords: ['protocol', 'json', 'aura_commands', 'schemas', 'tools', 'download'], actionType: 'page', glyph: '{}' },
  { id: 'page-issues', title: 'Issues & Roadmap', href: `${GITHUB_REPO}/issues`, external: true, subtitle: 'Report bugs, follow the roadmap and request features', keywords: ['issues', 'bugs', 'roadmap', 'github', 'feedback'], actionType: 'link', glyph: 'IS' },
  { id: 'page-blood-xr', title: 'Blood XR Engine', href: BLOOD_XR_REPO, external: true, subtitle: 'The open-source spatial engine powering Blood Aura worlds', keywords: ['blood xr', 'engine', 'github', 'runtime', 'wasm', 'bxr'], actionType: 'link', glyph: 'XR' },
  { id: 'page-hardware', title: 'XREAL Aura Hardware', href: './index.html#aura', subtitle: 'Optics, Micro-OLED panels, electrochromic dimming and Puck', keywords: ['xreal', 'aura', 'hardware', 'optics', 'specs', 'puck', 'micro oled'], actionType: 'page', glyph: 'HW' },
  { id: 'page-voice', title: 'Voice AI & NeuTTS', href: './index.html#voice', subtitle: '24 tools, OpenAI Subscription OAuth and 47 ms NeuTTS', keywords: ['voice', 'neutts', 'openai', 'tool calling', 'pkce', 'tts'], actionType: 'page', glyph: 'AI' },
  { id: 'page-video-library', title: '40 Live Feature Demos', href: './index.html#video-library', subtitle: 'Browse 40 live captured feature demo videos in the atlas library', keywords: ['video library', 'video-library', '40 demos', '40 live demos', 'feature demos', 'videos', 'gallery', 'showcase'], actionType: 'page', glyph: '40' },
  { id: 'page-demo-reel', title: '16-Chapter Demo Reel', href: './index.html#demo-reel-mount', subtitle: 'Watch the 16-chapter flagship Blood Aura v1.0.0 demo reel', keywords: ['demo reel', 'demo-reel', '16 chapter', '16-chapter', 'reel', 'video', 'cinema', 'tour'], actionType: 'page', glyph: '16' },
];

function makeItem(def) {
  const title = def.title;
  const subtitle = def.subtitle || '';
  const item = {
    id: def.id,
    group: def.group,
    groupLabel: def.group,
    title,
    label: title,
    subtitle,
    description: subtitle,
    glyph: def.glyph || '◆',
    icon: def.glyph || '◆',
    keywords: Array.isArray(def.keywords) ? def.keywords.slice() : [],
    kind: def.kind || (def.action && def.action.type) || 'item',
    action: { ...(def.action || {}) },
  };
  if (def.href) {
    item.href = def.href;
    item.url = def.href;
  }
  if (def.action && def.action.command) item.command = def.action.command;
  if (def.action && def.action.type === 'voice') item.runnable = true;
  if (def.external) item.external = true;
  if (def.tab) item.tab = def.tab;
  if (def.modeId) item.modeId = def.modeId;
  if (def.worldId) item.worldId = def.worldId;
  return item;
}

/**
 * Builds the curated Blood Aura spotlight catalog: 5 spatial modes,
 * 12 compiled Blood XR WASM worlds, 24 runnable voice command examples,
 * 26 Interactive Labs tabs, and 12 Pages & Docs shortcuts (79 items total).
 * Returns a fresh array of fresh item objects on every call.
 */
export function buildDefaultPaletteItems() {
  const items = [];

  for (const def of MODE_DEFS) {
    const action = { type: 'mode', modeId: def.modeId, label: def.title };
    items.push(
      makeItem({
        id: def.id,
        group: PALETTE_GROUPS.MODES,
        title: def.title,
        subtitle: def.subtitle,
        glyph: def.glyph,
        keywords: def.keywords,
        kind: 'mode',
        modeId: def.modeId,
        action,
      }),
    );
  }

  for (const def of WORLD_DEFS) {
    const href = `./arcade.html?world=${def.id}`;
    items.push(
      makeItem({
        id: `world-${def.id}`,
        group: PALETTE_GROUPS.WORLDS,
        title: def.title,
        subtitle: `Blood XR world · ${def.category} · ${def.tagline}`,
        glyph: def.title
          .split(/\s+/)
          .slice(0, 2)
          .map((part) => part[0])
          .join('')
          .toUpperCase(),
        keywords: [def.id, def.category, 'blood xr', 'wasm', 'world', 'arcade', ...def.keywords],
        kind: 'world',
        worldId: def.id,
        href,
        action: { type: 'world', worldId: def.id, href },
      }),
    );
  }

  for (const def of VOICE_COMMAND_EXAMPLES) {
    const command = def.example;
    const readableName = def.name.replace(/_/g, ' ');
    items.push(
      makeItem({
        id: `voice-${def.name}`,
        group: PALETTE_GROUPS.VOICE,
        title: command,
        subtitle: `Voice command · ${def.name} · runs live in the simulator`,
        glyph: 'VO',
        keywords: [def.name, readableName, def.category, 'voice', 'tool call', 'simulator', 'run', ...def.keywords],
        kind: 'voice',
        action: { type: 'voice', command, commandName: def.name },
      }),
    );
  }

  for (const def of LAB_DEFS) {
    items.push(
      makeItem({
        id: `lab-${def.id}`,
        group: PALETTE_GROUPS.LABS,
        title: def.title,
        subtitle: `Interactive Lab · ${def.subtitle}`,
        glyph: 'LB',
        keywords: ['interactive labs', 'labs hub', 'tab', def.tab, ...def.keywords],
        kind: 'lab',
        tab: def.tab,
        href: def.href,
        action: { type: 'lab', tab: def.tab, href: def.href },
      }),
    );
  }

  for (const def of PAGE_DEFS) {
    items.push(
      makeItem({
        id: def.id,
        group: PALETTE_GROUPS.PAGES,
        title: def.title,
        subtitle: def.subtitle,
        glyph: def.glyph,
        keywords: def.keywords,
        kind: def.actionType === 'link' ? 'link' : def.actionType === 'simulator' ? 'page' : 'page',
        href: def.href,
        external: Boolean(def.external),
        action: {
          type: def.actionType === 'simulator' ? 'simulator' : 'page',
          href: def.href,
          external: Boolean(def.external),
        },
      }),
    );
  }

  return items;
}

/* ── 3. Ranking, recency boost & group headers ───────────────────────────── */

function itemId(item, index) {
  if (item && typeof item.id === 'string' && item.id.trim()) return item.id;
  if (item && typeof item.id === 'number') return String(item.id);
  const title = item && (item.title || item.label || item.name);
  const slug = normalizePaletteText(title || 'item').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
  return `${slug || 'item'}-${index}`;
}

function itemTitle(item) {
  return String((item && (item.title || item.label || item.name || item.text)) ?? '');
}

function itemSubtitle(item) {
  return String((item && (item.subtitle || item.description || item.blurb)) ?? '');
}

function itemGroup(item) {
  return String((item && (item.group || item.groupLabel || item.section || item.category)) ?? 'Commands');
}

function itemGlyph(item) {
  const glyph = item && (item.glyph || item.icon || item.badge);
  if (glyph) return String(glyph);
  const initials = itemTitle(item)
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((word) => word[0])
    .join('')
    .toUpperCase();
  return initials || '◆';
}

/** Groups ranked results into ordered `{ label, group, items }` headers. */
export function groupPaletteResults(results) {
  const map = new Map();
  for (const result of results || []) {
    const label = result && (result.groupLabel || result.group) ? String(result.groupLabel || result.group) : 'Commands';
    if (!map.has(label)) map.set(label, []);
    map.get(label).push(result);
  }
  return Array.from(map, ([label, entries]) => ({ label, group: label, items: entries }));
}

/**
 * Splits ranked results into contiguous group runs so rendering keeps the same
 * order as the result array (DOM option indexes and `aria-activedescendant`
 * must match navigation/selection indexes even when a group appears again later).
 */
function groupPaletteRuns(results) {
  const runs = [];
  for (const result of results || []) {
    const label = result && (result.groupLabel || result.group) ? String(result.groupLabel || result.group) : 'Commands';
    const last = runs[runs.length - 1];
    if (last && last.label === label) last.items.push(result);
    else runs.push({ label, group: label, items: [result] });
  }
  return runs;
}

/**
 * Searches and ranks palette items.
 *
 * - Empty query → recents first (most recent first), then catalog order.
 * - Non-empty query → fuzzy matches ranked by score plus a recency boost.
 * - Each match is a plain result object (all item fields + `score`,
 *   `baseScore`, `recentBoost`, `recent`, `groupStart`, `item`).
 * - The returned array also exposes non-enumerable `results.groups` and
 *   `results.totalMatches` for rendering group headers.
 *
 * @param {Array<object>} items
 * @param {string} query
 * @param {{ limit?: number, recentIds?: string[] }} [options]
 */
export function searchPaletteItems(items, query = '', options = {}) {
  const source = Array.isArray(items) ? items : [];
  const limitOption = options && options.limit;
  const limit = limitOption === undefined ? 12 : Math.max(0, Math.trunc(Number(limitOption) || 0));
  const rawRecent = Array.isArray(options && options.recentIds) ? options.recentIds : [];
  const recentIds = [];
  for (const rawId of rawRecent) {
    if (rawId === null || rawId === undefined) continue;
    const id = String(rawId);
    if (id && !recentIds.includes(id)) recentIds.push(id);
  }
  const recentRank = new Map(recentIds.map((id, index) => [id, index]));

  const entries = [];
  const seenIds = new Set();
  source.forEach((item, originalIndex) => {
    if (!item || typeof item !== 'object') return;
    const id = itemId(item, originalIndex);
    if (seenIds.has(id)) return;
    seenIds.add(id);
    entries.push({ item, id, originalIndex });
  });

  const normalizedQuery = normalizePaletteText(query);
  const ranked = [];

  if (!normalizedQuery) {
    // Recency-first ordering for the empty query ("recent actions" shelf).
    const byId = new Map(entries.map((entry) => [entry.id, entry]));
    const ordered = [];
    const used = new Set();
    for (const id of recentIds) {
      const entry = byId.get(id);
      if (!entry || used.has(id)) continue;
      used.add(id);
      ordered.push({ ...entry, recentRank: recentRank.get(id) ?? -1 });
    }
    for (const entry of entries) {
      if (used.has(entry.id)) continue;
      ordered.push({ ...entry, recentRank: -1 });
    }

    for (const entry of ordered) {
      const recentIndex = entry.recentRank;
      const recent = recentIndex >= 0;
      const recentBoost = recent ? Math.max(8, 40 - recentIndex * 6) : 0;
      ranked.push({
        ...entry.item,
        item: entry.item,
        id: entry.id,
        title: itemTitle(entry.item) || entry.id,
        label: itemTitle(entry.item) || entry.id,
        subtitle: itemSubtitle(entry.item),
        description: itemSubtitle(entry.item),
        group: itemGroup(entry.item),
        groupLabel: itemGroup(entry.item),
        glyph: itemGlyph(entry.item),
        icon: itemGlyph(entry.item),
        score: recentBoost,
        baseScore: 0,
        recentBoost,
        recent,
        recentRank: recentIndex,
        groupStart: false,
        originalIndex: entry.originalIndex,
      });
    }
  } else {
    for (const entry of entries) {
      const baseScore = scoreFuzzyMatch(normalizedQuery, entry.item);
      if (!(baseScore > 0)) continue;
      const recentIndex = recentRank.has(entry.id) ? recentRank.get(entry.id) : -1;
      const recent = recentIndex >= 0;
      const recentBoost = recent ? Math.max(8, 40 - recentIndex * 6) : 0;
      const score = baseScore + recentBoost;
      ranked.push({
        ...entry.item,
        item: entry.item,
        id: entry.id,
        title: itemTitle(entry.item) || entry.id,
        label: itemTitle(entry.item) || entry.id,
        subtitle: itemSubtitle(entry.item),
        description: itemSubtitle(entry.item),
        group: itemGroup(entry.item),
        groupLabel: itemGroup(entry.item),
        glyph: itemGlyph(entry.item),
        icon: itemGlyph(entry.item),
        score: roundScore(score),
        baseScore: roundScore(baseScore),
        recentBoost,
        recent,
        recentRank: recentIndex,
        groupStart: false,
        originalIndex: entry.originalIndex,
      });
    }

    ranked.sort((a, b) => {
      if (b.score !== a.score) return b.score - a.score;
      // Recency breaks ties among equal fuzzy scores.
      if (a.recent !== b.recent) return a.recent ? -1 : 1;
      if (a.recent && b.recent && a.recentRank !== b.recentRank) return a.recentRank - b.recentRank;
      return a.originalIndex - b.originalIndex;
    });
  }

  const totalMatches = ranked.length;
  const limited = limit === 0 ? [] : ranked.slice(0, limit);

  const seenGroups = new Set();
  for (const result of limited) {
    if (!seenGroups.has(result.group)) {
      seenGroups.add(result.group);
      result.groupStart = true;
    }
  }

  const grouped = groupPaletteResults(limited);
  Object.defineProperties(limited, {
    groups: { value: grouped, enumerable: false, writable: false, configurable: true },
    totalMatches: { value: totalMatches, enumerable: false, writable: false, configurable: true },
  });
  return limited;
}

/* ── 4. Accessible spotlight markup & styles ─────────────────────────────── */

export const COMMAND_PALETTE_STYLE_ID = 'command-palette-styles';

/**
 * Returns the static accessible shell markup for the command palette.
 * `mountCommandPalette` builds the same structure with DOM calls so headless
 * hosts can run without an HTML parser; this string is useful for SSR checks.
 */
export function buildCommandPaletteMarkup(options = {}) {
  const id = options.id || BASE_ID;
  const titleId = `${id}-title`;
  const descId = `${id}-desc`;
  const inputId = `${id}-input`;
  const listId = `${id}-listbox`;
  const placeholder = options.placeholder || 'Search modes, worlds, voice commands, labs and docs…';
  return (
    `<div class="cp-root" id="${escapeAttr(id)}" data-cp-root hidden>` +
    `<div class="cp-backdrop" data-cp-backdrop aria-hidden="true"></div>` +
    `<div class="cp-dialog" role="dialog" aria-modal="true" aria-labelledby="${escapeAttr(titleId)}" aria-describedby="${escapeAttr(descId)}" data-cp-dialog>` +
    `<h2 class="cp-sr-only" id="${escapeAttr(titleId)}">Blood Aura Command Palette</h2>` +
    `<p class="cp-sr-only" id="${escapeAttr(descId)}">Search spatial modes, Blood XR worlds, voice commands, interactive labs and docs. Use arrow keys to move and Enter to run a command.</p>` +
    `<div class="cp-search">` +
    `<span class="cp-search-icon" aria-hidden="true">⌕</span>` +
    `<input class="cp-input" id="${escapeAttr(inputId)}" data-cp-input type="text" role="combobox" aria-expanded="true" aria-controls="${escapeAttr(listId)}" aria-autocomplete="list" aria-activedescendant="" aria-label="Search commands" placeholder="${escapeAttr(placeholder)}" autocomplete="off" spellcheck="false" />` +
    `<kbd class="cp-kbd">ESC</kbd>` +
    `</div>` +
    `<div class="cp-list" id="${escapeAttr(listId)}" role="listbox" aria-label="Command results" data-cp-list></div>` +
    `<div class="cp-empty" data-cp-empty hidden><b>No matching commands</b><span>Try “IMAX”, “Blood Hunt”, “voice”, or “docs”.</span></div>` +
    `<div class="cp-footer" aria-hidden="true"><span><kbd>↑</kbd><kbd>↓</kbd> Navigate</span><span><kbd>↵</kbd> Run</span><span><kbd>esc</kbd> Close</span><span><kbd>⌘K</kbd> / <kbd>Ctrl K</kbd> Toggle</span></div>` +
    `<div class="cp-sr-only" role="status" aria-live="polite" data-cp-status></div>` +
    `</div>` +
    `</div>`
  );
}

export const COMMAND_PALETTE_CSS = `
.cp-root[hidden]{display:none!important}
.cp-root{position:fixed;inset:0;z-index:9999;display:flex;align-items:flex-start;justify-content:center;padding:clamp(14px,8vh,92px) 16px 28px;font-family:var(--font-ui,"Inter",system-ui,-apple-system,"Segoe UI",sans-serif);color:#f7f4f6;-webkit-font-smoothing:antialiased}
.cp-backdrop{position:absolute;inset:0;background:radial-gradient(ellipse at 50% 0%,rgba(255,46,88,.18),transparent 55%),rgba(4,4,9,.74);backdrop-filter:blur(10px) saturate(130%);-webkit-backdrop-filter:blur(10px) saturate(130%);animation:cp-fade .16s ease-out both}
.cp-dialog{position:relative;width:min(760px,100%);max-height:min(76vh,720px);display:flex;flex-direction:column;border-radius:22px;border:1px solid rgba(255,255,255,.14);background:linear-gradient(180deg,rgba(20,16,26,.94),rgba(10,9,16,.96));box-shadow:0 32px 90px rgba(0,0,0,.62),0 0 0 1px rgba(255,46,88,.14) inset,0 1px 0 rgba(255,255,255,.08) inset;overflow:hidden;animation:cp-pop .2s cubic-bezier(.2,.9,.25,1.05) both}
.cp-dialog::before{content:"";position:absolute;inset:0;pointer-events:none;background:radial-gradient(560px 120px at 50% -8%,rgba(255,46,88,.22),transparent 70%);opacity:.85}
.cp-search{position:relative;display:flex;align-items:center;gap:10px;padding:16px 18px;border-bottom:1px solid rgba(255,255,255,.09);background:rgba(255,255,255,.025)}
.cp-search-icon{font-size:22px;line-height:1;color:#ff5277;filter:drop-shadow(0 0 10px rgba(255,46,88,.65));flex:none}
.cp-input{flex:1;min-width:0;appearance:none;border:0;outline:0;background:transparent;color:#fff;font:inherit;font-size:clamp(16px,1.8vw,19px);letter-spacing:.01em;padding:6px 0}
.cp-input::placeholder{color:rgba(247,244,246,.42)}
.cp-kbd,.cp-footer kbd{font-family:var(--font-mono,"JetBrains Mono",ui-monospace,SFMono-Regular,Menlo,monospace);font-size:10.5px;line-height:1;letter-spacing:.04em;padding:5px 7px;border-radius:7px;border:1px solid rgba(255,255,255,.16);background:rgba(255,255,255,.06);color:rgba(247,244,246,.72);box-shadow:0 1px 0 rgba(0,0,0,.4)}
.cp-list{flex:1;min-height:0;overflow-y:auto;overscroll-behavior:contain;padding:8px 8px 10px;scrollbar-width:thin;scrollbar-color:rgba(255,46,88,.55) transparent}
.cp-list::-webkit-scrollbar{width:8px}
.cp-list::-webkit-scrollbar-thumb{background:rgba(255,46,88,.42);border-radius:99px}
.cp-group{display:block;padding:2px 0 4px}
.cp-group-head{display:flex;align-items:center;justify-content:space-between;padding:11px 12px 6px;font-size:10.5px;font-weight:800;letter-spacing:.14em;text-transform:uppercase;color:rgba(247,244,246,.46)}
.cp-group-title{display:inline-flex;align-items:center;gap:8px}
.cp-group-title::before{content:"";width:5px;height:5px;border-radius:50%;background:#ff2e58;box-shadow:0 0 9px rgba(255,46,88,.9)}
.cp-group-count{font-variant-numeric:tabular-nums;font-weight:700;color:rgba(247,244,246,.32)}
.cp-item{display:flex;align-items:center;gap:12px;padding:10px 12px;border-radius:13px;cursor:pointer;border:1px solid transparent;transition:background .12s ease,border-color .12s ease,transform .12s ease;position:relative}
.cp-item + .cp-item{margin-top:2px}
.cp-item:hover{background:rgba(255,255,255,.045)}
.cp-item.is-active{background:linear-gradient(90deg,rgba(255,46,88,.2),rgba(255,46,88,.06) 55%,rgba(255,255,255,.03));border-color:rgba(255,46,88,.44);box-shadow:0 0 0 1px rgba(255,46,88,.08) inset,0 8px 26px rgba(0,0,0,.22)}
.cp-item.is-active::before{content:"";position:absolute;left:-1px;top:10px;bottom:10px;width:3px;border-radius:99px;background:#ff2e58;box-shadow:0 0 12px #ff2e58}
.cp-item-glyph{flex:none;width:36px;height:36px;display:grid;place-items:center;border-radius:10px;border:1px solid rgba(255,255,255,.13);background:linear-gradient(160deg,rgba(255,255,255,.08),rgba(255,255,255,.02));font-family:var(--font-mono,"JetBrains Mono",ui-monospace,monospace);font-size:11px;font-weight:800;letter-spacing:.04em;color:#ff7b96;text-shadow:0 0 12px rgba(255,46,88,.45)}
.cp-item-main{flex:1;min-width:0;display:flex;flex-direction:column;gap:2px}
.cp-item-title{font-size:14.5px;font-weight:650;line-height:1.32;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;color:#fff}
.cp-item-sub{font-size:12px;line-height:1.35;color:rgba(247,244,246,.56);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.cp-item mark{background:rgba(255,46,88,.28);color:#fff;border-radius:3px;padding:0 1px;box-shadow:0 0 0 1px rgba(255,46,88,.16)}
.cp-item-kind{flex:none;font-family:var(--font-mono,"JetBrains Mono",ui-monospace,monospace);font-size:9.5px;font-weight:700;letter-spacing:.09em;text-transform:uppercase;color:rgba(247,244,246,.46);border:1px solid rgba(255,255,255,.11);border-radius:99px;padding:4px 8px;background:rgba(255,255,255,.035)}
.cp-item.is-active .cp-item-kind{color:#ffd4dd;border-color:rgba(255,46,88,.44);background:rgba(255,46,88,.14)}
.cp-empty{display:flex;flex-direction:column;align-items:center;gap:6px;padding:38px 20px 42px;text-align:center;color:rgba(247,244,246,.58)}
.cp-empty[hidden]{display:none!important}
.cp-empty b{font-size:15px;color:#fff;font-weight:650}
.cp-empty span{font-size:12.5px;max-width:42ch;line-height:1.5}
.cp-footer{display:flex;flex-wrap:wrap;align-items:center;gap:8px 16px;padding:11px 16px;border-top:1px solid rgba(255,255,255,.08);background:rgba(0,0,0,.22);font-size:11px;color:rgba(247,244,246,.5)}
.cp-footer span{display:inline-flex;align-items:center;gap:5px;white-space:nowrap}
.cp-footer span:last-child{margin-left:auto;color:rgba(247,244,246,.38)}
.cp-sr-only{position:absolute!important;width:1px!important;height:1px!important;padding:0!important;margin:-1px!important;overflow:hidden!important;clip:rect(0,0,0,0)!important;white-space:nowrap!important;border:0!important}
@keyframes cp-fade{from{opacity:0}to{opacity:1}}
@keyframes cp-pop{from{opacity:0;transform:translateY(-10px) scale(.985)}to{opacity:1;transform:translateY(0) scale(1)}}
@media (max-width: 640px){.cp-root{padding:10px 8px 14px}.cp-dialog{max-height:84vh;border-radius:18px}.cp-footer span:last-child{display:none}.cp-item-sub{display:none}.cp-item{padding:11px 10px}.cp-item-glyph{width:32px;height:32px}}
@media (prefers-reduced-motion: reduce){.cp-backdrop,.cp-dialog{animation:none}.cp-item{transition:none}}
`;

/** Injects the scoped stylesheet once per document; returns the style element. */
export function ensureCommandPaletteStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const existing = typeof doc.getElementById === 'function' ? doc.getElementById(COMMAND_PALETTE_STYLE_ID) : null;
  if (existing) return existing;
  const style = doc.createElement('style');
  style.id = COMMAND_PALETTE_STYLE_ID;
  style.textContent = COMMAND_PALETTE_CSS;
  const head = doc.head || doc.documentElement || doc.body;
  if (head && typeof head.appendChild === 'function') head.appendChild(style);
  return style;
}

/* ── 5. Highlight helpers ────────────────────────────────────────────────── */

function collectMatchPositions(query, text) {
  const normalizedQuery = normalizePaletteText(query);
  if (!normalizedQuery) return [];
  const lowerText = String(text ?? '').toLowerCase();
  const positions = new Set();
  const tokens = normalizedQuery.split(' ').filter(Boolean);
  for (const token of tokens) {
    let from = 0;
    for (const ch of token) {
      const at = lowerText.indexOf(ch, from);
      if (at < 0) break;
      positions.add(at);
      from = at + 1;
    }
  }
  return Array.from(positions).sort((a, b) => a - b);
}

function renderHighlightedText(text, query) {
  const raw = String(text ?? '');
  const positions = collectMatchPositions(query, raw);
  if (!positions.length) return escapeHtml(raw);
  const set = new Set(positions);
  let html = '';
  let inMark = false;
  for (let i = 0; i < raw.length; i += 1) {
    const hit = set.has(i);
    if (hit && !inMark) {
      html += '<mark>';
      inMark = true;
    } else if (!hit && inMark) {
      html += '</mark>';
      inMark = false;
    }
    html += escapeHtml(raw[i]);
  }
  if (inMark) html += '</mark>';
  return html;
}

/* ── 6. Interactive mount ────────────────────────────────────────────────── */

/** True when the event target is a text-entry control where `/` should type. */
export function isTypingTarget(target) {
  if (!target) return false;
  const tag = String(target.tagName || target.nodeName || '').toUpperCase();
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
  if (target.isContentEditable) return true;
  const role = typeof target.getAttribute === 'function' ? target.getAttribute('role') : target.role;
  return role === 'textbox' || role === 'searchbox' || role === 'combobox';
}

function createEl(doc, tag, attrs = {}, text = null) {
  const el = doc.createElement(tag);
  for (const [key, value] of Object.entries(attrs)) {
    if (value === undefined || value === null || value === false) continue;
    if (key === 'class' || key === 'className') {
      el.className = value;
      if (typeof el.setAttribute === 'function') el.setAttribute('class', String(value));
    } else if (key === 'textContent') {
      el.textContent = String(value);
    } else if (value === true) {
      if (typeof el.setAttribute === 'function') el.setAttribute(key, '');
    } else if (typeof el.setAttribute === 'function') {
      el.setAttribute(key, String(value));
    } else {
      el[key] = String(value);
    }
  }
  if (text !== null && text !== undefined) el.textContent = String(text);
  return el;
}

function makeDomEvent(win, type, init = {}) {
  const Ctor = win && win.Event;
  if (typeof Ctor === 'function') {
    try {
      return new Ctor(type, init);
    } catch {
      /* fall through to a plain event-like object for lightweight mocks */
    }
  }
  return { type, bubbles: Boolean(init.bubbles), cancelable: Boolean(init.cancelable), ...init };
}

function makeCustomEvent(win, type, detail) {
  const Ctor = win && win.CustomEvent;
  if (typeof Ctor === 'function') {
    try {
      return new Ctor(type, { detail, bubbles: true });
    } catch {
      /* fall through */
    }
  }
  return { type, detail, bubbles: true };
}

function emitEvent(doc, win, type, detail) {
  try {
    const target = doc;
    if (target && typeof target.dispatchEvent === 'function') {
      target.dispatchEvent(makeCustomEvent(win, type, detail));
    }
  } catch {
    /* optional integration event */
  }
}

function readRecentIds(storage, key) {
  if (!storage || typeof storage.getItem !== 'function') return [];
  try {
    const raw = storage.getItem(key);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    const out = [];
    for (const value of parsed) {
      const id = String(value ?? '');
      if (id && !out.includes(id)) out.push(id);
      if (out.length >= MAX_RECENT_ACTIONS) break;
    }
    return out;
  } catch {
    return [];
  }
}

function writeRecentIds(storage, key, ids) {
  if (!storage || typeof storage.setItem !== 'function') return;
  try {
    storage.setItem(key, JSON.stringify(ids));
  } catch {
    /* storage can be unavailable or quota-limited */
  }
}

function sanitizeInitialRecents(value) {
  if (!Array.isArray(value)) return [];
  const out = [];
  for (const raw of value) {
    const id = String(raw ?? '');
    if (id && !out.includes(id)) out.push(id);
    if (out.length >= MAX_RECENT_ACTIONS) break;
  }
  return out;
}

function navigateTo(href, options, win, item) {
  if (!href) return;
  if (typeof options.onNavigate === 'function') {
    options.onNavigate(href, item);
    return;
  }
  if (options.navigate === false || !win) return;
  if (/^https?:\/\//i.test(href)) {
    if (typeof win.open === 'function') {
      try {
        win.open(href, '_blank', 'noopener,noreferrer');
      } catch {
        /* popup blocked */
      }
    }
    return;
  }
  try {
    if (win.location) {
      if (typeof win.location.assign === 'function') win.location.assign(href);
      else win.location.href = href;
    }
  } catch {
    /* navigation blocked in sandboxed hosts */
  }
}

function runVoiceCommand(command, options, doc, win) {
  if (typeof options.onVoiceCommand === 'function') {
    options.onVoiceCommand(command);
    return;
  }
  if (!doc) return;
  try {
    const input =
      (typeof doc.getElementById === 'function' && doc.getElementById('voice-input')) ||
      (typeof doc.querySelector === 'function' && doc.querySelector('#voice-input')) ||
      null;
    if (input) {
      input.value = command;
      if (typeof input.dispatchEvent === 'function') {
        input.dispatchEvent(makeDomEvent(win, 'input', { bubbles: true }));
      }
      const form =
        (typeof doc.getElementById === 'function' && doc.getElementById('voice-form')) ||
        (typeof doc.querySelector === 'function' && doc.querySelector('#voice-form')) ||
        null;
      if (form) {
        if (typeof form.requestSubmit === 'function') {
          form.requestSubmit();
        } else if (typeof form.dispatchEvent === 'function') {
          form.dispatchEvent(makeDomEvent(win, 'submit', { bubbles: true, cancelable: true }));
        }
      } else {
        const send =
          (typeof doc.getElementById === 'function' && doc.getElementById('voice-send')) ||
          (typeof doc.querySelector === 'function' && doc.querySelector('#voice-send')) ||
          null;
        if (send && typeof send.click === 'function') send.click();
      }
    }
  } catch {
    /* host simulator may not be mounted on this page */
  }
}

/** Runs an item's default action when no `options.onAction` override is given. */
function runDefaultAction(item, options, doc, win) {
  const action = (item && item.action) || {};
  const type = action.type || item.kind || 'link';
  const href = item.href || action.href || item.url || '';
  switch (type) {
    case 'voice': {
      runVoiceCommand(action.command || item.command || '', options, doc, win);
      emitEvent(doc, win, 'bloodaura:voice-command', {
        command: action.command || item.command || '',
        commandName: action.commandName || item.commandName || '',
        item,
      });
      break;
    }
    case 'mode': {
      const modeId = action.modeId || item.modeId || action.id || '';
      if (typeof options.onMode === 'function') {
        options.onMode(modeId, item);
      } else {
        try {
          const button =
            (typeof doc.querySelector === 'function' &&
              (doc.querySelector(`#mode-buttons [data-mode="${modeId}"]`) || doc.querySelector(`[data-mode="${modeId}"]`))) ||
            null;
          if (button && typeof button.click === 'function') button.click();
        } catch {
          /* ignore selector errors */
        }
      }
      emitEvent(doc, win, 'bloodaura:mode', { modeId, item });
      break;
    }
    case 'world': {
      const worldId = action.worldId || item.worldId || '';
      if (typeof options.onWorld === 'function') {
        options.onWorld(worldId, { ...item, href });
      } else {
        navigateTo(href, options, win, item);
      }
      emitEvent(doc, win, 'bloodaura:world', { worldId, href, item });
      break;
    }
    case 'lab': {
      const tab = action.tab || item.tab || '';
      if (typeof options.onLab === 'function') {
        options.onLab(tab, item);
      } else {
        navigateTo(href, options, win, item);
      }
      emitEvent(doc, win, 'bloodaura:lab', { tab, href, item });
      break;
    }
    case 'simulator':
    case 'page':
    case 'link':
    default: {
      navigateTo(href, options, win, item);
      emitEvent(doc, win, 'bloodaura:palette-navigate', { href, item });
      break;
    }
  }
}

/**
 * Mounts the interactive Spatial Spotlight Command Palette.
 *
 * @param {object} [options]
 * @param {Document} [options.document]
 * @param {Window} [options.window]
 * @param {Element} [options.container] Mount target (defaults to document.body).
 * @param {Array<object>} [options.items] Override catalog (defaults to built-ins).
 * @param {(item: object, context: object) => void} [options.onAction]
 * @param {boolean} [options.navigate=true]
 * @param {number} [options.limit=12]
 * @param {string[]} [options.recentIds]
 * @param {string} [options.storageKey]
 * @param {Storage} [options.storage] Injectable storage (localStorage by default).
 * @returns {null|object} Controller or null when no DOM is available.
 */
export function mountCommandPalette(options = {}) {
  const doc = options.document || (typeof globalThis.document !== 'undefined' ? globalThis.document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;
  const win = options.window || doc.defaultView || (typeof globalThis.window !== 'undefined' ? globalThis.window : null);

  let host = options.container || doc.body || doc.documentElement || null;
  if (!host || typeof host.appendChild !== 'function') return null;

  ensureCommandPaletteStyles(doc);

  // Unique DOM id: keep the base id for a fresh document, suffix on collision.
  let uid = options.id || BASE_ID;
  if (typeof doc.getElementById === 'function') {
    let n = 2;
    while (doc.getElementById(uid)) {
      uid = `${options.id || BASE_ID}-${n}`;
      n += 1;
    }
  }
  const titleId = `${uid}-title`;
  const descId = `${uid}-desc`;
  const inputId = `${uid}-input`;
  const listId = `${uid}-listbox`;

  const items = Array.isArray(options.items) ? options.items.slice() : buildDefaultPaletteItems();
  const limit = options.limit === undefined ? 12 : Math.max(1, Math.trunc(Number(options.limit) || 12));
  const storageKey = options.storageKey || STORAGE_KEY;
  let storage = options.storage === undefined ? null : options.storage;
  if (storage === null) {
    try {
      storage = win && win.localStorage ? win.localStorage : null;
    } catch {
      storage = null;
    }
  }

  const state = {
    isOpen: false,
    query: '',
    activeIndex: 0,
    results: [],
    groups: [],
    recentIds:
      options.recentIds !== undefined
        ? sanitizeInitialRecents(options.recentIds)
        : readRecentIds(storage, storageKey),
    lastFocused: null,
  };
  let destroyed = false;

  /* Build the DOM shell. */
  const root = createEl(doc, 'div', {
    id: uid,
    class: 'cp-root',
    'data-cp-root': '',
    hidden: '',
  });
  root.hidden = true;

  const backdrop = createEl(doc, 'div', {
    class: 'cp-backdrop',
    'data-cp-backdrop': '',
    'aria-hidden': 'true',
  });

  const dialog = createEl(doc, 'div', {
    class: 'cp-dialog',
    role: 'dialog',
    'aria-modal': 'true',
    'aria-labelledby': titleId,
    'aria-describedby': descId,
    'data-cp-dialog': '',
  });

  const title = createEl(doc, 'h2', { class: 'cp-sr-only', id: titleId }, 'Blood Aura Command Palette');
  const desc = createEl(
    doc,
    'p',
    { class: 'cp-sr-only', id: descId },
    'Search spatial modes, Blood XR worlds, voice commands, interactive labs and docs. Use arrow keys to move and Enter to run a command.',
  );

  const searchWrap = createEl(doc, 'div', { class: 'cp-search' });
  const searchIcon = createEl(doc, 'span', { class: 'cp-search-icon', 'aria-hidden': 'true' }, '⌕');
  const input = createEl(doc, 'input', {
    class: 'cp-input',
    id: inputId,
    'data-cp-input': '',
    type: 'text',
    role: 'combobox',
    'aria-expanded': 'true',
    'aria-controls': listId,
    'aria-autocomplete': 'list',
    'aria-activedescendant': '',
    'aria-label': 'Search commands',
    placeholder: options.placeholder || 'Search modes, worlds, voice commands, labs and docs…',
    autocomplete: 'off',
    spellcheck: 'false',
  });
  input.value = '';
  const escKbd = createEl(doc, 'kbd', { class: 'cp-kbd' }, 'ESC');
  searchWrap.appendChild(searchIcon);
  searchWrap.appendChild(input);
  searchWrap.appendChild(escKbd);

  const list = createEl(doc, 'div', {
    class: 'cp-list',
    id: listId,
    role: 'listbox',
    'aria-label': 'Command results',
    'data-cp-list': '',
  });

  const empty = createEl(doc, 'div', { class: 'cp-empty', 'data-cp-empty': '', hidden: '' });
  empty.hidden = true;
  const emptyTitle = createEl(doc, 'b', {}, 'No matching commands');
  const emptyHint = createEl(doc, 'span', {}, 'Try “IMAX”, “Blood Hunt”, “voice”, or “docs”.');
  empty.appendChild(emptyTitle);
  empty.appendChild(emptyHint);

  const footer = createEl(doc, 'div', { class: 'cp-footer', 'aria-hidden': 'true' });
  for (const parts of [
    ['↑', '↓', ' Navigate'],
    ['↵', ' Run'],
    ['esc', ' Close'],
    ['⌘K', ' / Ctrl K Toggle'],
  ]) {
    const span = createEl(doc, 'span');
    parts.forEach((part) => {
      if (part === '↑' || part === '↓' || part === '↵' || part === 'esc' || part === '⌘K') {
        span.appendChild(createEl(doc, 'kbd', {}, part));
      } else {
        span.appendChild(doc.createTextNode ? doc.createTextNode(part) : createEl(doc, 'span', {}, part));
      }
    });
    footer.appendChild(span);
  }

  const status = createEl(doc, 'div', {
    class: 'cp-sr-only',
    role: 'status',
    'aria-live': 'polite',
    'data-cp-status': '',
  });

  dialog.appendChild(title);
  dialog.appendChild(desc);
  dialog.appendChild(searchWrap);
  dialog.appendChild(list);
  dialog.appendChild(empty);
  dialog.appendChild(footer);
  dialog.appendChild(status);
  root.appendChild(backdrop);
  root.appendChild(dialog);
  host.appendChild(root);

  /* Rendering. */
  function renderList() {
    const results = state.results;
    const active = results[state.activeIndex] || null;
    const groups = groupPaletteRuns(results);
    state.groups = groups;

    let html = '';
    let optionIndex = 0;
    groups.forEach((groupEntry, groupIndex) => {
      const groupId = `${uid}-group-${groupIndex}`;
      html += `<div class="cp-group" role="group" aria-labelledby="${escapeAttr(groupId)}">`;
      html += `<div class="cp-group-head" id="${escapeAttr(groupId)}" role="presentation">`;
      html += `<span class="cp-group-title">${escapeHtml(groupEntry.label)}</span>`;
      html += `<span class="cp-group-count">${groupEntry.items.length}</span>`;
      html += `</div>`;
      groupEntry.items.forEach((result) => {
        const index = optionIndex;
        optionIndex += 1;
        const selected = index === state.activeIndex;
        const titleText = itemTitle(result);
        const subtitleText = itemSubtitle(result);
        const glyph = itemGlyph(result);
        const kind = String(result.kind || (result.action && result.action.type) || 'item');
        const optionId = `${uid}-option-${index}`;
        html +=
          `<div class="cp-item${selected ? ' is-active' : ''}" id="${escapeAttr(optionId)}" role="option" aria-selected="${selected ? 'true' : 'false'}" data-cp-item data-cp-index="${index}" data-cp-id="${escapeAttr(result.id)}" tabindex="-1">` +
          `<span class="cp-item-glyph" aria-hidden="true">${escapeHtml(glyph)}</span>` +
          `<span class="cp-item-main">` +
          `<span class="cp-item-title">${renderHighlightedText(titleText, state.query)}</span>` +
          (subtitleText ? `<span class="cp-item-sub">${escapeHtml(subtitleText)}</span>` : '') +
          `</span>` +
          `<span class="cp-item-kind">${escapeHtml(kind)}</span>` +
          `</div>`;
      });
      html += `</div>`;
    });

    list.innerHTML = html;
    empty.hidden = results.length > 0;
    if (empty.setAttribute) {
      if (results.length > 0) empty.setAttribute('hidden', '');
      else empty.removeAttribute('hidden');
    }
    input.setAttribute?.('aria-expanded', state.isOpen ? 'true' : 'false');
    if (active) {
      const activeId = `${uid}-option-${state.activeIndex}`;
      input.setAttribute?.('aria-activedescendant', activeId);
      try {
        if (typeof list.querySelector === 'function') {
          const activeEl = list.querySelector(`#${activeId}`);
          if (activeEl && typeof activeEl.scrollIntoView === 'function') {
            activeEl.scrollIntoView({ block: 'nearest' });
          }
        }
      } catch {
        /* scrollIntoView optional in mocks */
      }
    } else {
      input.setAttribute?.('aria-activedescendant', '');
    }
    status.textContent = results.length
      ? `${results.length} command${results.length === 1 ? '' : 's'} available`
      : 'No matching commands';
  }

  function refreshResults() {
    state.results = searchPaletteItems(items, state.query, {
      limit,
      recentIds: state.recentIds,
    });
    if (!state.results.length) state.activeIndex = 0;
    else state.activeIndex = clampNumber(state.activeIndex, 0, state.results.length - 1);
    renderList();
    return state.results;
  }

  function focusInput() {
    try {
      input.focus?.();
    } catch {
      /* ignore focus restrictions */
    }
  }

  function rememberRecent(id) {
    if (!id) return;
    state.recentIds = [id, ...state.recentIds.filter((entry) => entry !== id)].slice(0, MAX_RECENT_ACTIONS);
    writeRecentIds(storage, storageKey, state.recentIds);
  }

  function applyQuery(value, fromInput = false) {
    const nextQuery = String(value ?? '');
    state.query = nextQuery;
    if (!fromInput && input.value !== nextQuery) input.value = nextQuery;
    state.activeIndex = 0;
    const results = refreshResults();
    if (typeof options.onQueryChange === 'function') {
      options.onQueryChange(state.query, getState());
    }
    return results;
  }

  function open(initialQuery) {
    if (destroyed) return api;
    if (!state.isOpen) {
      state.isOpen = true;
      state.lastFocused = doc.activeElement || null;
      state.query = typeof initialQuery === 'string' ? initialQuery : '';
      state.activeIndex = 0;
      input.value = state.query;
      root.hidden = false;
      if (typeof root.removeAttribute === 'function') root.removeAttribute('hidden');
      else root.hidden = false;
      refreshResults();
      focusInput();
      if (typeof options.onOpen === 'function') options.onOpen(getState());
    } else {
      focusInput();
      if (typeof initialQuery === 'string' && initialQuery !== state.query) applyQuery(initialQuery);
    }
    return api;
  }

  function close() {
    if (!state.isOpen) return api;
    state.isOpen = false;
    root.hidden = true;
    if (typeof root.setAttribute === 'function') root.setAttribute('hidden', '');
    state.query = '';
    state.activeIndex = 0;
    if (input.value) input.value = '';
    refreshResults();
    const restore = state.lastFocused;
    state.lastFocused = null;
    if (restore && typeof restore.focus === 'function') {
      try {
        restore.focus();
      } catch {
        /* ignore */
      }
    }
    if (typeof options.onClose === 'function') options.onClose(getState());
    return api;
  }

  function toggle(initialQuery) {
    return state.isOpen ? close() : open(initialQuery);
  }

  function isOpen() {
    return state.isOpen;
  }

  function setQuery(query) {
    if (destroyed) return [];
    return applyQuery(query, false);
  }

  function selectIndex(index) {
    const total = state.results.length;
    if (!total) {
      state.activeIndex = 0;
      renderList();
      return null;
    }
    state.activeIndex = clampNumber(Math.trunc(Number(index) || 0), 0, total - 1);
    renderList();
    return state.results[state.activeIndex] || null;
  }

  function moveActive(delta) {
    const total = state.results.length;
    if (!total) return null;
    const next = ((state.activeIndex + delta) % total + total) % total;
    return selectIndex(next);
  }

  function executeResult(result) {
    if (!result) return null;
    const source = result.item || result;
    const id = result.id || (source && source.id) || '';
    rememberRecent(String(id));
    const context = {
      ...getState(),
      item: source,
      source: 'command-palette',
    };
    close();
    let callbackResult;
    if (typeof options.onAction === 'function') {
      callbackResult = options.onAction(source, context);
    } else {
      runDefaultAction(source, options, doc, win);
    }
    if (typeof options.onExecuted === 'function') options.onExecuted(source, context);
    return callbackResult === undefined ? source : callbackResult;
  }

  function executeActive() {
    if (destroyed || !state.isOpen) {
      return null;
    }
    const result = state.results[state.activeIndex];
    if (!result) return null;
    executeResult(result);
    return result;
  }

  function getState() {
    const activeResult = state.results[state.activeIndex] || null;
    return {
      open: state.isOpen,
      isOpen: state.isOpen,
      query: state.query,
      activeIndex: state.activeIndex,
      activeId: activeResult ? activeResult.id : null,
      activeItem: activeResult ? activeResult.item || activeResult : null,
      results: state.results.slice(),
      groups: state.groups.map((entry) => ({
        label: entry.label,
        group: entry.group,
        items: entry.items.slice(),
      })),
      recentIds: state.recentIds.slice(),
      itemCount: items.length,
      totalResults: state.results.length,
      totalMatches: state.results.totalMatches ?? state.results.length,
    };
  }

  function onInputEvent(event) {
    const value = event && event.target && typeof event.target.value === 'string' ? event.target.value : input.value;
    applyQuery(value, true);
  }

  function onRootClick(event) {
    const target = event && event.target;
    if (!target) return;
    const closest = typeof target.closest === 'function' ? target.closest.bind(target) : null;
    if (target === backdrop || (closest && closest('[data-cp-backdrop]'))) {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      close();
      return;
    }
    const itemEl = closest ? closest('[data-cp-item]') : target.getAttribute && target.getAttribute('data-cp-item') !== null ? target : null;
    if (!itemEl) return;
    const rawIndex = typeof itemEl.getAttribute === 'function' ? itemEl.getAttribute('data-cp-index') : null;
    const index = Number(rawIndex);
    if (Number.isInteger(index) && index >= 0 && index < state.results.length) {
      state.activeIndex = index;
      executeResult(state.results[index]);
    }
  }

  function onKeyDown(event) {
    if (!event || destroyed || event.isComposing) return;
    const key = typeof event.key === 'string' ? event.key : '';
    const lower = key.toLowerCase();
    const mod = Boolean(event.metaKey || event.ctrlKey);
    const isK = lower === 'k' || event.code === 'KeyK';

    if (mod && !event.altKey && isK) {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      if (!state.isOpen) open();
      else focusInput();
      return;
    }

    if (!state.isOpen) {
      if (lower === '/' && !mod && !event.altKey && !isTypingTarget(event.target)) {
        if (typeof event.preventDefault === 'function') event.preventDefault();
        open();
      }
      return;
    }

    if (lower === 'escape' || key === 'Esc') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      close();
      return;
    }
    if (lower === 'arrowdown') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      moveActive(1);
      return;
    }
    if (lower === 'arrowup') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      moveActive(-1);
      return;
    }
    if (lower === 'home') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      selectIndex(0);
      return;
    }
    if (lower === 'end') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      selectIndex(state.results.length - 1);
      return;
    }
    if (lower === 'enter') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      executeActive();
      return;
    }
    if (lower === 'tab') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      focusInput();
    }
  }

  const keyTarget = options.keyTarget || doc;
  keyTarget.addEventListener('keydown', onKeyDown);
  input.addEventListener('input', onInputEvent);
  root.addEventListener('click', onRootClick);

  // Initialize results for the closed state so getState() is immediately useful.
  refreshResults();

  function destroy() {
    if (destroyed) return;
    destroyed = true;
    keyTarget.removeEventListener('keydown', onKeyDown);
    input.removeEventListener('input', onInputEvent);
    root.removeEventListener('click', onRootClick);
    if (state.isOpen && state.lastFocused && typeof state.lastFocused.focus === 'function') {
      try {
        state.lastFocused.focus();
      } catch {
        /* ignore */
      }
    }
    state.isOpen = false;
    state.lastFocused = null;
    try {
      if (root.parentNode && typeof root.parentNode.removeChild === 'function') {
        root.parentNode.removeChild(root);
      } else if (typeof root.remove === 'function') {
        root.remove();
      }
    } catch {
      /* ignore */
    }
    if (typeof options.onDestroy === 'function') options.onDestroy();
  }

  const api = {
    open,
    close,
    toggle,
    isOpen,
    setQuery,
    selectIndex,
    executeActive,
    getState,
    destroy,
    // Small read-only conveniences for hosts/tests.
    get element() {
      return root;
    },
    get input() {
      return input;
    },
    get list() {
      return list;
    },
  };
  return api;
}

export default mountCommandPalette;
