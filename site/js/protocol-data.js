// Blood Aura — client-side mirror of shared/protocol/aura_commands.json plus the
// catalogs that drive the live spatial simulator and marketing site.
// Pure data + pure helpers: no DOM access, safe to import from Node tests.

export const PROTOCOL_VERSION = '1.0.0';

/** The five Blood Aura spatial modes (mirrors protocol.modes). */
export const MODES = [
  {
    id: 'command_center',
    label: 'Command Center',
    short: 'Command',
    defaultDimming: 2,
    targetRefreshHz: 90,
    curvatureDeg: 24,
    description: 'Curved panoramic multi-app productivity arc supporting unlimited live Android & web panels.',
    blurb: 'A curved panoramic arc for unlimited Android and web panels — everything in reach, nothing in your way.',
    backdrop: 'orbital_ring',
    accent: '#ff2e58',
  },
  {
    id: 'imax_cinema',
    label: 'IMAX Cinema',
    short: 'IMAX',
    defaultDimming: 5,
    targetRefreshHz: 90,
    curvatureDeg: 42,
    description: 'Ultra-wide curved virtual theater screen with max electrochromic dimming and spatial Bose audio.',
    blurb: 'One ultra-wide screen bent 42° around your eyes, lenses dimmed to blackout, Bose spatial audio carrying the room.',
    backdrop: 'midnight_cinema',
    accent: '#ff2e58',
  },
  {
    id: 'hyper_gaming',
    label: 'Hyper Gaming',
    short: 'Gaming',
    defaultDimming: 4,
    targetRefreshHz: 120,
    curvatureDeg: 30,
    description: '120Hz low-latency gaming rig supporting USB-C DP-In consoles, cloud streaming, and native Blood XR 3D games.',
    blurb: '120Hz, 3ms X1S reprojection, USB-C DP-In consoles and a 30° cockpit built for controller-free and gamepad play.',
    backdrop: 'cyber_deck',
    accent: '#38bdf8',
  },
  {
    id: 'focus_pod',
    label: 'Focus Pod',
    short: 'Focus',
    defaultDimming: 3,
    targetRefreshHz: 90,
    curvatureDeg: 12,
    description: 'Single pinned primary workspace with peripheral distraction dimming and ambient soundscape.',
    blurb: 'One primary panel pulled close. Everything else recedes into the dark so you can ship.',
    backdrop: 'orbital_ring',
    accent: '#f5c451',
  },
  {
    id: 'spatial_party',
    label: 'Spatial Sandbox',
    short: 'Sandbox',
    defaultDimming: 1,
    targetRefreshHz: 90,
    curvatureDeg: 18,
    description: 'Mixed-reality passthrough blending live Blood XR 3D worlds with floating social, media, and browser panels.',
    blurb: 'Full mixed-reality passthrough: live Blood XR worlds below, social feeds and media floating around you.',
    backdrop: 'crimson_nebula',
    accent: '#38bdf8',
  },
];

export const MODE_BY_ID = Object.fromEntries(MODES.map((mode) => [mode.id, mode]));

/** All 24 commands in the shared Blood Aura spatial protocol. Order matches the JSON. */
export const COMMANDS = [
  { name: 'open_app', category: 'windows', description: 'Launch any installed Android app, web URL, USB-C DP-In feed, or Blood XR 3D world into a new floating spatial panel.' },
  { name: 'close_app', category: 'windows', description: 'Close a specific spatial panel by ID, title, or close all non-pinned windows.' },
  { name: 'focus_window', category: 'windows', description: 'Bring a floating panel into the center 70-degree FOV sweet spot and elevate its input focus.' },
  { name: 'arrange_workspace', category: 'layout', description: 'Auto-arrange all open spatial windows into an ergonomic 3D layout around the user.' },
  { name: 'move_resize_window', category: 'windows', description: "Adjust a panel's 3D position, scale, distance, or screen curvature." },
  { name: 'pin_window', category: 'windows', description: 'Pin or unpin a panel to a 6DoF room world anchor or head-follow HUD mode.' },
  { name: 'switch_mode', category: 'workspace', description: "Switch Blood Aura's active experience preset (Command Center, IMAX Cinema, Hyper Gaming, Focus Pod, Spatial Sandbox)." },
  { name: 'set_electrochromic_dimming', category: 'hardware', description: "Set XREAL Aura's 5-level electronic electrochromic lens tint (0 = full clear passthrough, 5 = cinema blackout) or auto mode." },
  { name: 'set_refresh_rate', category: 'hardware', description: 'Select display refresh rate on XREAL Aura dual Sony Micro-OLED panels (72Hz battery saver, 90Hz balanced, 120Hz gaming).' },
  { name: 'set_display_brightness', category: 'hardware', description: 'Adjust Micro-OLED luminance (up to 1050 nits peak).' },
  { name: 'media_control', category: 'media', description: 'Control playback, seek, theater curvature, ambient backlight, and spatial subtitles in Cinema mode.' },
  { name: 'audio_control', category: 'audio', description: 'Control Bose open-ear spatial audio volume, EQ profile, and per-window spatialization.' },
  { name: 'launch_blood_xr_world', category: 'blood_xr', description: "Launch a native or WebXR Blood XR 3D experience directly inside Blood Aura's spatial stage." },
  { name: 'mutate_xr_scene', category: 'blood_xr', description: 'Live-edit the running Blood XR 3D environment via voice (lighting mood, accent glow, stage geometry, floating widgets).' },
  { name: 'gaming_profile', category: 'gaming', description: 'Configure Hyper Gaming mode: low-latency X1S mode, USB-C DP-In external display passthrough, HUD overlays, and Bluetooth gamepad mapping.' },
  { name: 'set_voice_persona', category: 'voice', description: "Switch the local on-device NeuTTS Mini 1 voice speaker, language, or cloned custom voice." },
  { name: 'start_voice_clone', category: 'voice', description: "Begin recording a 5-8 second voice sample through Aura's 4-mic array to create a local NeuTTS Mini 1 cloned voice (.mtv)." },
  { name: 'save_workspace_snapshot', category: 'workspace', description: 'Save the current arrangement of unlimited open apps, anchors, dimming, and Blood XR theme as a named recallable space.' },
  { name: 'load_workspace_snapshot', category: 'workspace', description: 'Restore a previously saved named workspace layout.' },
  { name: 'recenter_space', category: 'hardware', description: "Recenter all floating panels and Blood XR origin to the user's current head orientation." },
  { name: 'toggle_hand_rays', category: 'input', description: 'Configure bare-hand interaction rays, pinch sensitivity, palm radial menu side, and compute puck touchpad mode.' },
  { name: 'customize_theme', category: 'ui', description: "Customize Blood Aura's additive-optics spatial glass UI theme, chrome opacity, and glow intensity." },
  { name: 'list_open_windows', category: 'windows', description: 'Return the full inventory of currently open floating panels, positions, active focus, and hardware telemetry.' },
  { name: 'capture_spatial_moment', category: 'hardware', description: "Capture a mixed-reality screenshot or clip combining Aura's RGB AI camera (with privacy LED) and floating spatial UI." },
];

export const COMMAND_NAMES = COMMANDS.map((command) => command.name);
export const COMMAND_BY_NAME = Object.fromEntries(COMMANDS.map((command) => [command.name, command]));

/** Experience layouts available to arrange_workspace + the preset layouts. */
export const ARRANGE_LAYOUTS = [
  { id: 'panoramic_arc', label: 'Panoramic Arc', blurb: 'A 70° curved arc of floating panels.' },
  { id: 'cinema_hero', label: 'Cinema Hero', blurb: 'One giant curved screen with everything else at the edges.' },
  { id: 'tiered_wall', label: 'Tiered Wall', blurb: 'A multi-row wall of windows.' },
  { id: 'carousel_ring', label: '360° Carousel Ring', blurb: 'Every panel distributed in a ring around you.' },
  { id: 'gaming_cockpit', label: 'Gaming Cockpit', blurb: 'Main 120Hz feed flanked by chat and media.' },
  { id: 'stacked_focus', label: 'Stacked Focus', blurb: 'Primary panel front and centre, others receding behind.' },
];

export const LAYOUT_BY_ID = Object.fromEntries(ARRANGE_LAYOUTS.map((layout) => [layout.id, layout]));

/** Spatial glass theme presets (css tokens mirror these in styles/tokens.css). */
export const THEMES = {
  blood_crimson: {
    id: 'blood_crimson',
    label: 'Blood Crimson',
    primary: '#ff2e58',
    secondary: '#38bdf8',
    hot: '#ff8aa3',
    deep: '#6d0a22',
    wash: '255,46,88',
    wash2: '56,189,248',
  },
  prism_cyan: {
    id: 'prism_cyan',
    label: 'Prism Cyan',
    primary: '#38bdf8',
    secondary: '#ff2e58',
    hot: '#bae6fd',
    deep: '#0b3a55',
    wash: '56,189,248',
    wash2: '255,46,88',
  },
  obsidian_gold: {
    id: 'obsidian_gold',
    label: 'Obsidian Gold',
    primary: '#f5c451',
    secondary: '#ff2e58',
    hot: '#ffe7a3',
    deep: '#5a430b',
    wash: '245,196,81',
    wash2: '255,46,88',
  },
  pure_minimal: {
    id: 'pure_minimal',
    label: 'Pure Minimal',
    primary: '#f4f6fb',
    secondary: '#9aa4b2',
    hot: '#ffffff',
    deep: '#333847',
    wash: '244,246,251',
    wash2: '154,164,178',
  },
  neon_arcade: {
    id: 'neon_arcade',
    label: 'Neon Arcade',
    primary: '#b06bff',
    secondary: '#2dffb3',
    hot: '#e3ccff',
    deep: '#3a1a6b',
    wash: '176,107,255',
    wash2: '45,255,179',
  },
};

export const THEME_LIST = Object.values(THEMES);

/** Nine languages, ten regional locales — matches the set_voice_persona protocol enum. */
export const LOCALES = ['en', 'en-GB', 'fr', 'de', 'es', 'pt', 'it', 'ko', 'zh', 'ja'];

export const LANGUAGES = [
  { id: 'en', label: 'English', native: 'English', locales: ['en', 'en-GB'], code: 'EN' },
  { id: 'fr', label: 'French', native: 'Français', locales: ['fr'], code: 'FR' },
  { id: 'de', label: 'German', native: 'Deutsch', locales: ['de'], code: 'DE' },
  { id: 'es', label: 'Spanish', native: 'Español', locales: ['es'], code: 'ES' },
  { id: 'pt', label: 'Portuguese', native: 'Português', locales: ['pt'], code: 'PT' },
  { id: 'it', label: 'Italian', native: 'Italiano', locales: ['it'], code: 'IT' },
  { id: 'ko', label: 'Korean', native: '한국어', locales: ['ko'], code: 'KO' },
  { id: 'zh', label: 'Chinese', native: '中文', locales: ['zh'], code: 'ZH' },
  { id: 'ja', label: 'Japanese', native: '日本語', locales: ['ja'], code: 'JA' },
];

export const LANGUAGE_BY_ID = Object.fromEntries(LANGUAGES.map((language) => [language.id, language]));

/** Normalises loose language input ("British English", "ja", "Français") to a protocol locale. */
export function resolveLocaleCode(input) {
  if (input == null) return null;
  const raw = String(input).trim();
  if (!raw) return null;
  if (LOCALES.includes(raw)) return raw;
  const norm = raw
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[_\s]+/g, ' ')
    .trim();
  const aliases = {
    en: 'en',
    'en us': 'en',
    'en-us': 'en',
    'en usa': 'en',
    'us english': 'en',
    'american english': 'en',
    english: 'en',
    'en gb': 'en-GB',
    'en-gb': 'en-GB',
    'en uk': 'en-GB',
    'en-uk': 'en-GB',
    british: 'en-GB',
    'british english': 'en-GB',
    uk: 'en-GB',
    'uk english': 'en-GB',
    fr: 'fr',
    france: 'fr',
    french: 'fr',
    francais: 'fr',
    de: 'de',
    german: 'de',
    deutsch: 'de',
    es: 'es',
    spanish: 'es',
    espanol: 'es',
    castellano: 'es',
    pt: 'pt',
    portuguese: 'pt',
    portugues: 'pt',
    it: 'it',
    italian: 'it',
    italiano: 'it',
    ko: 'ko',
    korean: 'ko',
    hangul: 'ko',
    zh: 'zh',
    'zh cn': 'zh',
    'zh-cn': 'zh',
    chinese: 'zh',
    mandarin: 'zh',
    ja: 'ja',
    jp: 'ja',
    japanese: 'ja',
  };
  if (aliases[norm]) return aliases[norm];
  const base = norm.split(/[-\s]/)[0];
  if (LOCALES.includes(base) && base !== 'en') return base;
  return null;
}

export function resolveVoiceId(input) {
  if (input == null) return null;
  const raw = String(input).trim();
  if (!raw) return null;
  if (VOICE_BY_ID[raw]) return raw;
  const norm = raw
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
  const hit = VOICES.find((voice) => {
    const name = voice.name.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
    return name === norm || voice.id === norm || name.replace(/\s+/g, '') === norm.replace(/\s+/g, '');
  });
  return hit ? hit.id : null;
}

export const LOCALE_LABELS = {
  en: 'English (US)',
  'en-GB': 'English (UK)',
  fr: 'French',
  de: 'German',
  es: 'Spanish',
  pt: 'Portuguese',
  it: 'Italian',
  ko: 'Korean',
  zh: 'Chinese',
  ja: 'Japanese',
};

/** NeuTTS Mini 1 built-in voices: 22 speakers across 9 languages / 10 locales. */
export const VOICES = [
  { id: 'amelia', name: 'Amelia', locale: 'en', style: 'Warm Cinematic', tagline: 'Golden-hour narrator with a velvet edge.', pitch: 1.04, rate: 0.98 },
  { id: 'oscar', name: 'Oscar', locale: 'en', style: 'Calm Baritone', tagline: 'Late-night radio calm for long sessions.', pitch: 0.82, rate: 0.94 },
  { id: 'nova', name: 'Nova', locale: 'en', style: 'Bright Assistant', tagline: 'Crisp, quick and impossible to ignore.', pitch: 1.16, rate: 1.05 },
  { id: 'atlas', name: 'Atlas', locale: 'en', style: 'Deep Narrator', tagline: 'Trailer-grade weight for big moments.', pitch: 0.74, rate: 0.9 },
  { id: 'juno', name: 'Juno', locale: 'en', style: 'Playful Spark', tagline: 'Upbeat co-pilot for chaotic sandboxes.', pitch: 1.22, rate: 1.08 },
  { id: 'ivy', name: 'Ivy', locale: 'en-GB', style: 'Crisp Editorial', tagline: 'London studio polish, every syllable cut clean.', pitch: 1.06, rate: 0.97 },
  { id: 'theo', name: 'Theo', locale: 'en-GB', style: 'Dry Wit', tagline: 'Understated British deadpan for your HUD.', pitch: 0.9, rate: 0.96 },
  { id: 'camille', name: 'Camille', locale: 'fr', style: 'Parisian Silk', tagline: 'Smooth French phrasing with a smoky finish.', pitch: 1.08, rate: 0.98 },
  { id: 'remy', name: 'Rémy', locale: 'fr', style: 'Left Bank Low', tagline: 'Low, thoughtful and effortlessly cinematic.', pitch: 0.84, rate: 0.94 },
  { id: 'lena', name: 'Lena', locale: 'de', style: 'Studio Precision', tagline: 'Clear Berlin articulation built for commands.', pitch: 1.02, rate: 1.0 },
  { id: 'marcus', name: 'Marcus', locale: 'de', style: 'Measured Anchor', tagline: 'Steady, grounded German broadcast tone.', pitch: 0.82, rate: 0.95 },
  { id: 'sofia', name: 'Sofía', locale: 'es', style: 'Velvet Castilian', tagline: 'Warm Madrid cadence with a bright smile.', pitch: 1.08, rate: 1.0 },
  { id: 'mateo', name: 'Mateo', locale: 'es', style: 'Sunlit Storyteller', tagline: 'Relaxed Latin American flow that puts you at ease.', pitch: 0.92, rate: 0.99 },
  { id: 'ines', name: 'Inês', locale: 'pt', style: 'Lisbon Breeze', tagline: 'Soft European Portuguese with a musical lilt.', pitch: 1.06, rate: 0.96 },
  { id: 'joao', name: 'João', locale: 'pt', style: 'Bossa Baritone', tagline: 'Rio warmth with a slow, confident swing.', pitch: 0.84, rate: 0.93 },
  { id: 'aria', name: 'Aria', locale: 'it', style: 'Opera Whisper', tagline: 'Expressive Italian line with theatrical air.', pitch: 1.1, rate: 0.99 },
  { id: 'luca', name: 'Luca', locale: 'it', style: 'Cinematic Smooth', tagline: 'Relaxed Milano cool for late-night cinema.', pitch: 0.86, rate: 0.96 },
  { id: 'minji', name: 'Minji', locale: 'ko', style: 'Seoul Studio', tagline: 'Clean, luminous Korean with soft consonants.', pitch: 1.12, rate: 1.0 },
  { id: 'jihoon', name: 'Jihoon', locale: 'ko', style: 'Calm Hanok', tagline: 'Unhurried, grounded Korean with a warm low end.', pitch: 0.86, rate: 0.95 },
  { id: 'mei', name: 'Mei', locale: 'zh', style: 'Shanghai Lantern', tagline: 'Poised Mandarin with a bright, modern finish.', pitch: 1.08, rate: 0.98 },
  { id: 'haruka', name: 'Haruka', locale: 'ja', style: 'Tokyo Neon', tagline: 'Crystal-clear Japanese with an anime-tinged lift.', pitch: 1.1, rate: 1.01 },
  { id: 'ren', name: 'Ren', locale: 'ja', style: 'Quiet Ronin', tagline: 'Low, deliberate Japanese for focused work.', pitch: 0.84, rate: 0.93 },
];

export const VOICE_BY_ID = Object.fromEntries(VOICES.map((voice) => [voice.id, voice]));

/** Maps a voice locale (en, en-GB, fr…) to its language group (en, fr…). */
export function voiceLanguage(voiceOrLocale) {
  const locale = typeof voiceOrLocale === 'string' ? voiceOrLocale : voiceOrLocale?.locale;
  return locale ? locale.split('-')[0] : 'en';
}

export function voicesForLanguage(languageId) {
  if (!languageId || languageId === 'all') return VOICES.slice();
  return VOICES.filter((voice) => voiceLanguage(voice) === languageId);
}

// Shared by the drawer, simulator and voice parser. The parity test checks
// these lightweight entries against both the Android catalog and the arcade.
function bundledWorld(id, title, description, genre, color, glyph, backdrop, aliases) {
  return { id, title, description, genre, color, glyph, backdrop, aliases,
    appId: id, bundled: true, accent: color, tagline: description };
}

export const BUNDLED_XR_WORLDS = [
  bundledWorld('blood-aura', 'Aura Stage', 'Panels around a glowing orb', 'stage', '#FF3B5C', 'ST', 'orbital_ring', ['aura stage', 'blood aura stage']),
  bundledWorld('aura-solar', 'Aura Solar', 'The planets circling the sun', 'learn', '#F5B942', 'SO', 'orbital_ring', ['solar', 'solar system']),
  bundledWorld('aura-zen', 'Aura Zen', 'A quiet sand garden with a pond', 'calm', '#FF8FB1', 'ZN', 'passthrough_clear', ['zen', 'zen garden']),
  bundledWorld('aura-pulse', 'Aura Pulse', 'Catch the light as it flies at you', 'game', '#7C9CFF', 'PU', 'crimson_nebula', ['pulse', 'aurapulse']),
  bundledWorld('aura-beats', 'Aura Beats', 'Tap pads to build a beat', 'music', '#A78BFA', 'BT', 'cyber_deck', ['beats', 'beat pads']),
  bundledWorld('aura-synth', 'Aura Synth', 'Patch glowing modules together', 'music', '#5EEAD4', 'SY', 'cyber_deck', ['synth', 'modular synth', 'aura synth modular']),
  bundledWorld('aura-tabletop', 'Aura Tabletop', 'A chessboard on the table', 'game', '#38BDF8', 'TT', 'passthrough_clear', ['tabletop', 'chess']),
  bundledWorld('aura-whiteboard', 'Aura Whiteboard', 'Draw with light in the air', 'create', '#67E8F9', 'WB', 'passthrough_clear', ['whiteboard']),
  bundledWorld('aura-studio3d', 'Aura Studio 3D', 'Build a figure out of blocks', 'create', '#60A5FA', '3D', 'passthrough_clear', ['studio 3d', 'studio3d', 'aura studio']),
  bundledWorld('aura-earth', 'Aura Earth', 'A globe to turn and explore', 'learn', '#38BDF8', 'EA', 'orbital_ring', ['globe', 'aura earth globe']),
  bundledWorld('aura-cinema', 'Aura Cinema', 'A screening room with lights to dim', 'watch', '#E7D9B0', 'CI', 'midnight_cinema', ['cinema world']),
  bundledWorld('aura-cyberdeck', 'Aura Cyberdeck', 'A wall of moving charts', 'work', '#FF5C8A', 'CD', 'cyber_deck', ['cyberdeck', 'aura cyber deck']),
];

/**
 * The app catalog behind the dock, app drawer, parser and simulator renderer.
 * `screen` selects the bespoke canvas UI drawn for each app; `target` is what open_app receives.
 */
export const APPS = [
  {
    id: 'youtube',
    title: 'YouTube Cinema',
    short: 'YouTube',
    monogram: 'YT',
    category: 'Media',
    kind: 'media_player',
    screen: 'youtube',
    color: '#ff2e58',
    width: 1.28,
    aspect: 16 / 9,
    curve: 20,
    dock: true,
    description: '4K HDR cinema player with spatial subtitles and ambient glow.',
    aliases: ['youtube', 'youtube cinema', 'yt'],
  },
  {
    id: 'plex',
    title: 'Plex',
    short: 'Plex',
    monogram: 'PX',
    category: 'Media',
    kind: 'media_player',
    screen: 'plex',
    color: '#e5a00d',
    width: 1.22,
    aspect: 16 / 9,
    curve: 18,
    dock: true,
    description: 'Your media server, floating in a curved theater.',
    aliases: ['plex', 'plex media', 'plex cinema'],
  },
  {
    id: 'spotify',
    title: 'Spotify',
    short: 'Spotify',
    monogram: 'SP',
    category: 'Media',
    kind: 'android_app',
    screen: 'spotify',
    color: '#1ed760',
    width: 0.98,
    aspect: 1.6,
    curve: 12,
    dock: true,
    description: 'Spatial now-playing with per-window Bose anchoring.',
    aliases: ['spotify', 'spotify music'],
  },
  {
    id: 'discord',
    title: 'Discord',
    short: 'Discord',
    monogram: 'DC',
    category: 'Social',
    kind: 'android_app',
    screen: 'discord',
    color: '#5865f2',
    width: 0.98,
    aspect: 1.6,
    curve: 12,
    dock: true,
    description: '#spatial-lounge, voice rooms and DMs hanging beside your games.',
    aliases: ['discord'],
  },
  {
    id: 'chrome',
    title: 'Chrome',
    short: 'Chrome',
    monogram: 'CH',
    category: 'Web & Tools',
    kind: 'web_panel',
    screen: 'chrome',
    color: '#38bdf8',
    width: 1.18,
    aspect: 1.6,
    curve: 14,
    dock: true,
    description: 'Full desktop-class browser panels on the open web.',
    aliases: ['chrome', 'google chrome', 'browser', 'chrome browser'],
  },
  {
    id: 'vscode',
    title: 'VS Code Web',
    short: 'VS Code',
    monogram: 'VS',
    category: 'Web & Tools',
    kind: 'web_panel',
    screen: 'vscode',
    color: '#2f9cf4',
    width: 1.28,
    aspect: 1.6,
    curve: 14,
    dock: true,
    description: 'A crisp 32 PPD IDE with terminal and docs side by side.',
    aliases: ['vs code', 'vscode', 'vs code web', 'code editor'],
  },
  {
    id: 'notes',
    title: 'Notes',
    short: 'Notes',
    monogram: 'NT',
    category: 'Web & Tools',
    kind: 'android_app',
    screen: 'notes',
    color: '#f5c451',
    width: 0.92,
    aspect: 1.5,
    curve: 10,
    dock: false,
    description: 'Scratchpad with a watchful gold accent.',
    aliases: ['notes', 'note', 'memos', 'notes app'],
  },
  {
    id: 'terminal',
    title: 'Terminal',
    short: 'Terminal',
    monogram: 'TR',
    category: 'Web & Tools',
    kind: 'android_app',
    screen: 'terminal',
    color: '#2dffb3',
    width: 1.1,
    aspect: 1.6,
    curve: 8,
    dock: false,
    description: 'A luminous shell for Android tools and Blood builds.',
    aliases: ['terminal', 'shell', 'command line'],
  },
  {
    id: 'steamlink',
    title: 'Steam Link',
    short: 'Steam Link',
    monogram: 'SL',
    category: 'Gaming & Input',
    kind: 'android_app',
    screen: 'gaming',
    color: '#66c0f4',
    width: 1.34,
    aspect: 16 / 9,
    curve: 24,
    dock: true,
    description: 'Stream your PC library at 120Hz straight into a cockpit panel.',
    aliases: ['steam link', 'steamlink', 'steam remote play', 'steam'],
  },
  {
    id: 'dpin',
    title: 'DP-In Console',
    short: 'DP-In',
    monogram: 'DP',
    category: 'Gaming & Input',
    kind: 'dp_in_stream',
    screen: 'gaming',
    color: '#f97316',
    width: 1.38,
    aspect: 16 / 9,
    curve: 26,
    dock: true,
    description: 'USB-C DP Alt Mode capture from Steam Deck, Switch, PS5 or a laptop.',
    aliases: ['dp-in', 'dp in', 'dp_in', 'dp-in console', 'dp in console', 'external display', 'capture feed', 'nintendo switch', 'ps5', 'steam deck', 'laptop feed'],
  },
  ...BUNDLED_XR_WORLDS.map(({ id, title, glyph, color, description, aliases }) => ({
    id, title, short: title, monogram: glyph, category: 'Blood XR Worlds', kind: 'blood_xr_world',
    screen: 'bundled', color, width: 1.34, aspect: 16 / 9, curve: 18, dock: false,
    worldId: id, description, aliases,
  })),
  {
    id: 'bloodhunt',
    title: 'Blood Hunt',
    short: 'Blood Hunt',
    monogram: 'BH',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'bloodhunt',
    color: '#ff2e58',
    width: 1.34,
    aspect: 16 / 9,
    curve: 18,
    dock: true,
    worldId: 'blood-hunt',
    description: 'Crimson wave-survival FPS built for bare hands and 120Hz.',
    aliases: ['blood hunt', 'bloodhunt', 'blood hunt xr'],
  },
  {
    id: 'veinshot',
    title: 'Veinshot',
    short: 'Veinshot',
    monogram: 'VE',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'veinshot',
    color: '#38bdf8',
    width: 1.3,
    aspect: 16 / 9,
    curve: 16,
    dock: true,
    worldId: 'veinshot',
    description: 'Rail-guided precision target runs in a prism-lit range.',
    aliases: ['veinshot', 'vein shot'],
  },
  {
    id: 'mechanicvr',
    title: 'Mechanic VR',
    short: 'Mechanic VR',
    monogram: 'MV',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'mechanicvr',
    color: '#f5c451',
    width: 1.3,
    aspect: 16 / 9,
    curve: 16,
    dock: true,
    worldId: 'mechanic-vr',
    description: 'Hands-on garage sim: tear down and rebuild engines in 6DoF.',
    aliases: ['mechanic vr', 'mechanicvr', 'mechanic'],
  },
  {
    id: 'bloodmart',
    title: 'BloodMart',
    short: 'BloodMart',
    monogram: 'BM',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'bloodmart',
    color: '#7dd3fc',
    width: 1.3,
    aspect: 16 / 9,
    curve: 16,
    dock: false,
    worldId: 'bloodmart',
    description: 'Night-shift store chaos: stock shelves and survive the oddities.',
    aliases: ['bloodmart', 'blood mart'],
  },
  {
    id: 'holdmybeer',
    title: 'Hold My Beer',
    short: 'Hold My Beer',
    monogram: 'HB',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'holdmybeer',
    color: '#ffb347',
    width: 1.26,
    aspect: 16 / 9,
    curve: 16,
    dock: false,
    worldId: 'hold-my-beer',
    description: 'Physics party game: balance, pour, toss — one more round.',
    aliases: ['hold my beer', 'holdmybeer', 'beer'],
  },
  {
    id: 'interiordesigner',
    title: 'Interior Designer VR',
    short: 'Interior Designer',
    monogram: 'ID',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'interior',
    color: '#a78bfa',
    width: 1.3,
    aspect: 16 / 9,
    curve: 16,
    dock: false,
    worldId: 'interior-designer-vr',
    description: 'Furnish rooms in real time, then walk through your design.',
    aliases: ['interior designer vr', 'interior designer', 'interior design vr', 'interior designer'],
  },
  {
    id: 'velour',
    title: 'Velour Hair Studio',
    short: 'Velour',
    monogram: 'VL',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'velour',
    color: '#ff8aa3',
    width: 1.26,
    aspect: 16 / 9,
    curve: 16,
    dock: false,
    worldId: 'velour-hair-studio',
    description: 'Spatial hair & colour sandbox: sculpt, style, and preview in 3D.',
    aliases: ['velour hair studio', 'velour studio', 'velour', 'hair studio'],
  },
  {
    id: 'aurahub',
    title: 'Aura Hub',
    short: 'Aura Hub',
    monogram: 'AH',
    category: 'Blood XR Worlds',
    kind: 'blood_xr_world',
    screen: 'aurahub',
    color: '#c4b5fd',
    width: 1.3,
    aspect: 16 / 9,
    curve: 18,
    dock: false,
    worldId: 'aura-hub',
    description: 'The orbital foyer where every Blood XR world begins.',
    aliases: ['aura hub', 'aurahub'],
  },
];

export const APP_BY_ID = Object.fromEntries(APPS.map((app) => [app.id, app]));

/** App categories in drawer display order. */
export const APP_CATEGORIES = ['Media', 'Social', 'Web & Tools', 'Gaming & Input', 'Blood XR Worlds'];

/** Blood XR titles that launch directly inside Blood Aura. */
export const BLOOD_XR_WORLDS = [
  ...BUNDLED_XR_WORLDS,
  {
    id: 'blood-hunt',
    appId: 'bloodhunt',
    title: 'Blood Hunt',
    genre: 'Wave-survival FPS',
    tagline: 'Crimson tide. Zero controllers.',
    description: 'A neon-lit horde defence built for 6DoF hands, 26-joint tracking and 120Hz panic.',
    color: '#ff2e58',
    accent: '#38bdf8',
    glyph: 'BH',
    backdrop: 'crimson_nebula',
  },
  {
    id: 'veinshot',
    appId: 'veinshot',
    title: 'Veinshot',
    genre: 'Arcade rail shooter',
    tagline: 'Every shot bends the light.',
    description: 'Rail-guided precision runs through a prism-lit range with combo scoring and spatial bullet time.',
    color: '#38bdf8',
    accent: '#ff2e58',
    glyph: 'VE',
    backdrop: 'orbital_ring',
  },
  {
    id: 'mechanic-vr',
    appId: 'mechanicvr',
    title: 'Mechanic VR',
    genre: 'Hands-on garage sim',
    tagline: 'Torque it with your bare hands.',
    description: 'Tear down engines, chase a rattle and rebuild them bolt by bolt in a full 6DoF bay.',
    color: '#f5c451',
    accent: '#38bdf8',
    glyph: 'MV',
    backdrop: 'cyber_deck',
  },
  {
    id: 'bloodmart',
    appId: 'bloodmart',
    title: 'BloodMart',
    genre: 'Spatial store sim',
    tagline: 'Open 24/7. Stocked with oddities.',
    description: 'Stock shelves, scan strange products and survive the night shift at the strangest corner store in XR.',
    color: '#7dd3fc',
    accent: '#ff2e58',
    glyph: 'BM',
    backdrop: 'orbital_ring',
  },
  {
    id: 'hold-my-beer',
    appId: 'holdmybeer',
    title: 'Hold My Beer',
    genre: 'Physics party game',
    tagline: 'Balance. Pour. Toss. Repeat.',
    description: 'A physics party sandbox of wobbly trays, foam physics and multiplayer dares in passthrough.',
    color: '#ffb347',
    accent: '#ff2e58',
    glyph: 'HB',
    backdrop: 'passthrough_clear',
  },
  {
    id: 'interior-designer-vr',
    appId: 'interiordesigner',
    title: 'Interior Designer VR',
    genre: 'Room-scale design studio',
    tagline: 'Furnish it. Then walk through it.',
    description: 'Swap materials, drag furniture with two hands and step inside full room-scale redesigns instantly.',
    color: '#a78bfa',
    accent: '#38bdf8',
    glyph: 'ID',
    backdrop: 'orbital_ring',
  },
  {
    id: 'velour-hair-studio',
    appId: 'velour',
    title: 'Velour Hair Studio',
    genre: 'Spatial styling sandbox',
    tagline: 'Cut, colour and preview in 3D.',
    description: 'Sculpt hair volume with hands, mix colour live and preview looks in a softly lit virtual studio.',
    color: '#ff8aa3',
    accent: '#f5c451',
    glyph: 'VL',
    backdrop: 'midnight_cinema',
  },
  {
    id: 'aura-hub',
    appId: 'aurahub',
    title: 'Aura Hub',
    genre: 'Blood XR foyer',
    tagline: 'The orbital foyer for every world.',
    description: 'A calm orbital lobby where Blood XR worlds, snapshots and friends stay docked.',
    color: '#c4b5fd',
    accent: '#38bdf8',
    glyph: 'AH',
    backdrop: 'orbital_ring',
  },
];

export const WORLD_BY_ID = Object.fromEntries(BLOOD_XR_WORLDS.map((world) => [world.id, world]));

/** Human labels for the five electrochromic dimming levels. */
export const DIM_LABELS = [
  'Clear passthrough',
  'Light tint',
  'Balanced tint',
  'Deep focus tint',
  'Near blackout',
  'Full cinema blackout',
];

export const BACKDROP_LABELS = {
  passthrough_clear: 'Passthrough Clear',
  crimson_nebula: 'Crimson Nebula',
  cyber_deck: 'Cyber Deck',
  midnight_cinema: 'Midnight Cinema',
  orbital_ring: 'Orbital Ring',
};

export const EQ_LABELS = {
  bose_spatial: 'Bose Spatial',
  cinema_bass: 'Cinema Bass',
  gaming_footsteps: 'Gaming Footsteps',
  voice_clarity: 'Voice Clarity',
};

export const ANCHOR_LABELS = {
  world_6dof: 'World 6DoF',
  body_follow: 'Body Follow',
  head_hud: 'Head HUD',
};

export const PUCK_LABELS = {
  laser_pointer: 'Laser pointer',
  trackpad: 'Touchpad',
  scroll_wheel: 'Scroll wheel',
};

/** Voice prompts featured in the simulator (demo chips). */
export const VOICE_PROMPTS = [
  'Switch to IMAX Cinema and dim lenses to 5',
  'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit',
  'Arrange all apps in a 360 carousel ring',
  'Switch voice to Amelia and change theme to Prism Cyan',
  'Launch Blood Hunt world and make the scene a crimson nebula',
  'Save this workspace as Cinema Night, then recenter my space',
];
