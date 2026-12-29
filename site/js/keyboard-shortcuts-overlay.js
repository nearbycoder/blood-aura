// Blood Aura — Spatial Shortcuts Cheat Sheet & Live Input Visualizer (`?` overlay).
// Zero-dependency ES module that is safe to import in Node (no DOM access at import time):
//   - `SHORTCUT_GROUPS`      frozen catalogue of keyboard, bare-hand gesture, gamepad & watch
//                            crown shortcuts grouped in 5 clean categories.
//   - `filterShortcuts`      pure search across labels, combos, keys and group titles.
//   - `formatKeyCombo`       platform-aware keycap formatting (`Mod` → `⌘` / `Ctrl`).
//   - `normalizeKeyEvent`    normalizes KeyboardEvents into readable live telemetry and matches
//                            them against the shortcut catalogue.
//   - `mountShortcutsOverlay` mounts the interactive overlay: opens on `?` (ignoring editable
//                            inputs), closes on `Esc` / backdrop click, live filter search,
//                            macOS / Windows & Linux platform toggle, and a live
//                            "Key & Gamepad Press Tester" pill that lights matching rows.

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. Constants & frozen shortcut catalogue
 * ───────────────────────────────────────────────────────────────────────────── */

export const SHORTCUTS_STYLE_ID = 'keyboard-shortcuts-overlay-styles';
export const DEFAULT_PLATFORM = 'mac';

export const PLATFORM_OPTIONS = Object.freeze([
  Object.freeze({ id: 'mac', label: 'macOS' }),
  Object.freeze({ id: 'win', label: 'Windows & Linux' }),
]);

export const GAMEPAD_TEST_INPUTS = Object.freeze([
  Object.freeze({ input: 'LB', label: 'LB' }),
  Object.freeze({ input: 'RB', label: 'RB' }),
  Object.freeze({ input: 'Guide+DPad', label: 'Guide+D-Pad' }),
  Object.freeze({ input: 'WatchCrown', label: 'Watch Crown' }),
]);

const RAW_SHORTCUT_GROUPS = [
  {
    id: 'navigation',
    title: 'Navigation & Search',
    icon: '⌘',
    accent: '#7c9cff',
    shortcuts: [
      {
        id: 'command-palette',
        combo: 'Mod+K',
        keys: ['Mod+K'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Spatial Command Palette',
        description: 'Search apps, actions, and 6DoF world anchors',
      },
      {
        id: 'toggle-shortcuts',
        combo: '?',
        keys: ['?'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Toggle Shortcuts Overlay',
        description: 'Show or hide this spatial cheat sheet',
      },
      {
        id: 'close-dialog',
        combo: 'Esc',
        keys: ['Esc'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Close Active Dialog/Drawer',
        description: 'Dismiss the focused sheet, drawer, or palette',
      },
      {
        id: 'spatial-modes',
        combo: '1–5',
        keys: ['1', '2', '3', '4', '5'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Switch 5 Spatial Modes',
        description: 'Jump between Home, Cinema, Work, Play, and Travel',
      },
    ],
  },
  {
    id: 'workspace',
    title: 'Spatial Workspace',
    icon: '▣',
    accent: '#ff4b5f',
    shortcuts: [
      {
        id: 'recenter-space',
        combo: 'R',
        keys: ['R'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Recenter 6DoF Space',
        description: 'Re-anchor floating windows around your current head pose',
      },
      {
        id: 'dimming-level',
        combo: '0–5',
        keys: ['0', '1', '2', '3', '4', '5'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Electrochromic Dimming Level',
        description: 'Step the visor tint from clear (0) to full shade (5)',
      },
      {
        id: 'focus-panel',
        combo: 'F',
        keys: ['F'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Focus / Maximize Active Panel',
        description: 'Expand or restore the focused spatial window',
      },
      {
        id: 'pin-panel',
        combo: 'P',
        keys: ['P'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Pin Panel to 6DoF World Anchor',
        description: 'Lock the active panel in world space or release it',
      },
      {
        id: 'radial-menu',
        combo: 'M',
        keys: ['M'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Toggle Radial Hand Menu',
        description: 'Open the quick radial controls beside your wrist',
      },
    ],
  },
  {
    id: 'voice',
    title: 'Voice & NeuTTS',
    icon: '◉',
    accent: '#ff8a5c',
    shortcuts: [
      {
        id: 'voice-orb',
        combo: 'V / Space',
        keys: ['V', 'Space'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Hold/Toggle Voice Orb',
        description: 'Hold for push-to-talk or tap to toggle on-device NeuTTS',
      },
      {
        id: 'interpreter-lang',
        combo: 'L',
        keys: ['L'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Cycle 9 Interpreter Languages',
        description: 'Rotate the live translation pair between 9 languages',
      },
      {
        id: 'barge-in',
        combo: 'B',
        keys: ['B'],
        padInputs: [],
        kind: 'keyboard',
        label: 'Barge-In / Stop Speech',
        description: 'Cut off the assistant voice and take the floor',
      },
    ],
  },
  {
    id: 'gestures',
    title: '26-Joint Bare-Hand Gestures',
    icon: '✋',
    accent: '#4fe3c1',
    shortcuts: [
      {
        id: 'pinch-select',
        combo: 'Index-Thumb Pinch',
        keys: [],
        padInputs: [],
        kind: 'gesture',
        label: 'Select & Drag Panel',
        description: 'Precision pinch on any window frame to grab and drag',
      },
      {
        id: 'double-pinch',
        combo: 'Double Pinch',
        keys: [],
        padInputs: [],
        kind: 'gesture',
        label: 'Maximize / Play-Pause',
        description: 'Double-pinch to maximize a panel or toggle media playback',
      },
      {
        id: 'palm-dock',
        combo: 'Open Palm Hold',
        keys: [],
        padInputs: [],
        kind: 'gesture',
        label: 'Summon Radial OS Dock',
        description: 'Hold an open palm to call the 6DoF app dock',
      },
      {
        id: 'two-hand-pull',
        combo: 'Two-Hand Pull',
        keys: [],
        padInputs: [],
        kind: 'gesture',
        label: 'Resize & Curve Screen',
        description: 'Pull both hands apart to scale or curve a cinema panel',
      },
      {
        id: 'wrist-flip',
        combo: 'Wrist Flip',
        keys: [],
        padInputs: [],
        kind: 'gesture',
        label: 'Quick Status & Dimming',
        description: 'Flip your wrist inward to peek at status and tint controls',
      },
    ],
  },
  {
    id: 'gamepad',
    title: 'Gamepad & Watch Crown',
    icon: '⌾',
    accent: '#c084fc',
    shortcuts: [
      {
        id: 'bumper-cycle',
        combo: 'LB / RB',
        keys: [],
        padInputs: ['LB', 'RB'],
        kind: 'gamepad',
        label: 'Cycle Focus Window',
        description: 'Step focus backward (LB) or forward (RB) through windows',
      },
      {
        id: 'guide-dpad',
        combo: 'Guide + D-Pad',
        keys: [],
        padInputs: ['Guide+DPad', 'DPad'],
        kind: 'gamepad',
        label: 'Dimming & Volume',
        description: 'Hold Guide and use D-Pad up/down or left/right',
      },
      {
        id: 'watch-crown',
        combo: 'Watch Crown Twist',
        keys: [],
        padInputs: ['WatchCrown', 'Crown'],
        kind: 'gamepad',
        label: 'Fine Electrochromic Dimmer',
        description: 'Twist the paired watch crown for 1% tint steps',
      },
    ],
  },
];

const deepFreeze = (value) => {
  if (value && typeof value === 'object' && !Object.isFrozen(value)) {
    Object.freeze(value);
    for (const key of Object.keys(value)) deepFreeze(value[key]);
  }
  return value;
};

/** Frozen catalogue of all 20 spatial shortcuts across 5 categories. */
export const SHORTCUT_GROUPS = deepFreeze(RAW_SHORTCUT_GROUPS);

export const SHORTCUT_GROUP_ORDER = Object.freeze(SHORTCUT_GROUPS.map((g) => g.id));

/** Flat list of every shortcut (with `groupId` / `groupTitle` attached), frozen. */
export const ALL_SHORTCUTS = deepFreeze(
  SHORTCUT_GROUPS.flatMap((group) =>
    group.shortcuts.map((shortcut) => ({
      ...shortcut,
      groupId: group.id,
      groupTitle: group.title,
    })),
  ),
);

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. Pure helpers
 * ───────────────────────────────────────────────────────────────────────────── */

const PLATFORM_ALIASES = {
  mac: 'mac',
  macos: 'mac',
  'mac os': 'mac',
  osx: 'mac',
  darwin: 'mac',
  apple: 'mac',
  win: 'win',
  windows: 'win',
  windows10: 'win',
  windows11: 'win',
  linux: 'win',
  win32: 'win',
  'windows & linux': 'win',
  'windows/linux': 'win',
  other: 'win',
};

/** Normalize platform aliases to `'mac'` or `'win'` (Windows & Linux share Ctrl). */
export function normalizePlatform(platform) {
  if (platform === null || platform === undefined) return DEFAULT_PLATFORM;
  const key = String(platform).trim().toLowerCase();
  if (PLATFORM_ALIASES[key]) return PLATFORM_ALIASES[key];
  if (/^(mac|darwin|osx|apple)/.test(key)) return 'mac';
  if (/(win|linux|bsd|chromeos)/.test(key)) return 'win';
  return DEFAULT_PLATFORM;
}

/**
 * Format a canonical key combo for a platform.
 * Adapts `Mod` to `⌘` on macOS and `Ctrl` on Windows/Linux; other tokens pass through.
 * @param {string} combo e.g. `'Mod+K'`, `'Mod+Shift+L'`, `'?'`
 * @param {{ platform?: string }} [options]
 */
export function formatKeyCombo(combo, options = {}) {
  if (combo === null || combo === undefined) return '';
  const platform = normalizePlatform(options?.platform ?? DEFAULT_PLATFORM);
  const modLabel = platform === 'mac' ? '⌘' : 'Ctrl';
  const text = String(combo);
  if (!text) return '';
  return text
    .split('+')
    .map((part) => {
      const token = part.trim();
      if (/^mod$/i.test(token)) return modLabel;
      if (/^(cmd|command)$/i.test(token)) return platform === 'mac' ? '⌘' : 'Ctrl';
      return token;
    })
    .join('+');
}

/** Display string for a shortcut's combo (keyboard combos are platform-formatted). */
export function displayShortcutCombo(shortcut, platform = DEFAULT_PLATFORM) {
  if (!shortcut) return '';
  if (shortcut.kind === 'keyboard') {
    return formatKeyCombo(shortcut.combo, { platform });
  }
  return String(shortcut.combo ?? '');
}

/** Look up a shortcut + group metadata by id. Returns `null` when unknown. */
export function getShortcutById(id) {
  if (id === null || id === undefined) return null;
  const target = String(id);
  for (const group of SHORTCUT_GROUPS) {
    for (const shortcut of group.shortcuts) {
      if (shortcut.id === target) {
        return { shortcut, groupId: group.id, groupTitle: group.title };
      }
    }
  }
  return null;
}

/**
 * Filter shortcut groups by a free-text query (case-insensitive, multi-token AND).
 * Matches shortcut labels, combos, keys, descriptions and group titles. Empty groups are
 * dropped when a query is present. Never mutates the input groups.
 * @param {Array} groups
 * @param {string} query
 */
export function filterShortcuts(groups = SHORTCUT_GROUPS, query = '') {
  const source = Array.isArray(groups) ? groups : SHORTCUT_GROUPS;
  const term = String(query ?? '').trim().toLowerCase();
  if (!term) {
    return source.map((group) => ({
      ...group,
      shortcuts: Array.isArray(group.shortcuts) ? group.shortcuts.slice() : [],
    }));
  }
  const tokens = term.split(/\s+/).filter(Boolean);
  const result = [];
  for (const group of source) {
    const groupHay = `${group.title ?? ''} ${group.id ?? ''} ${group.icon ?? ''}`.toLowerCase();
    const shortcuts = (Array.isArray(group.shortcuts) ? group.shortcuts : []).filter((shortcut) => {
      const keyList = Array.isArray(shortcut.keys) ? shortcut.keys.join(' ') : '';
      const padList = Array.isArray(shortcut.padInputs) ? shortcut.padInputs.join(' ') : '';
      // Primary haystack: anything visibly printed on the row or its category.
      const primaryHay = [
        shortcut.label ?? '',
        shortcut.combo ?? '',
        shortcut.description ?? '',
        shortcut.id ?? '',
        keyList,
        padList,
        groupHay,
      ]
        .join(' ')
        .toLowerCase();
      // Keyword aliases only satisfy tokens of 3+ chars so a query like "k" matches a key
      // combo instead of every "keyboard" row.
      const keywordHay = [
        shortcut.kind ?? '',
        shortcut.kind === 'keyboard' ? 'cmd ctrl mod keyboard key' : '',
        shortcut.kind === 'gesture' ? 'bare-hand hand gesture' : '',
        shortcut.kind === 'gamepad' ? 'controller pad watch' : '',
      ]
        .join(' ')
        .toLowerCase();
      return tokens.every(
        (token) => primaryHay.includes(token) || (token.length >= 3 && keywordHay.includes(token)),
      );
    });
    if (shortcuts.length > 0) result.push({ ...group, shortcuts });
  }
  return result;
}

/**
 * Returns true when a keyboard event target is a text-entry surface that must keep its
 * own keystrokes (inputs, textareas, selects, and contenteditable subtrees).
 */
export function isEditableTarget(target) {
  if (!target || (typeof target !== 'object' && typeof target !== 'function')) return false;
  if (target.isContentEditable === true) return true;
  const tag = String(target.tagName ?? target.nodeName ?? '').toLowerCase();
  if (tag === 'input' || tag === 'textarea' || tag === 'select') return true;

  const readContentEditable = (node) => {
    if (!node || typeof node !== 'object') return null;
    if (typeof node.getAttribute === 'function') {
      const attr = node.getAttribute('contenteditable');
      if (attr !== null && attr !== undefined) return String(attr).trim().toLowerCase();
    }
    if (typeof node.contentEditable === 'string') {
      return node.contentEditable.trim().toLowerCase();
    }
    return null;
  };

  const own = readContentEditable(target);
  if (own === '' || own === 'true' || own === 'plaintext-only') return true;
  if (own === 'false') return false;

  let node = target.parentElement ?? target.parentNode ?? null;
  let depth = 0;
  while (node && depth < 12) {
    if (node.nodeType === 9) break; // document
    if (node.isContentEditable === true) return true;
    const attr = readContentEditable(node);
    if (attr === '' || attr === 'true' || attr === 'plaintext-only') return true;
    node = node.parentElement ?? node.parentNode ?? null;
    depth += 1;
  }
  return false;
}

const MODIFIER_KEY_NAMES = new Set([
  'Shift',
  'Control',
  'Ctrl',
  'Alt',
  'AltGraph',
  'Meta',
  'OS',
  'CapsLock',
  'Fn',
  'FnLock',
]);

const keyFromCode = (code) => {
  if (!code) return '';
  if (/^Key[A-Z]$/.test(code)) return code.slice(3).toLowerCase();
  if (/^Digit[0-9]$/.test(code)) return code.slice(5);
  if (code === 'Space') return ' ';
  if (code === 'Escape') return 'Escape';
  if (code === 'NumpadSpace') return ' ';
  return '';
};

const normalizeKeyName = (rawKey) => {
  if (rawKey === ' ' || rawKey === 'Spacebar' || rawKey === 'Space') return 'Space';
  if (rawKey === 'Escape' || rawKey === 'Esc') return 'Esc';
  if (rawKey === 'Control') return 'Ctrl';
  if (rawKey === 'Meta' || rawKey === 'OS') return 'Cmd';
  if (rawKey.length === 1) {
    return /[a-z]/i.test(rawKey) ? rawKey.toUpperCase() : rawKey;
  }
  return rawKey;
};

const augmentShortcut = (shortcut, group) => ({
  ...shortcut,
  groupId: group.id,
  groupTitle: group.title,
});

/** Find every keyboard shortcut matching a canonical combo string. */
export function matchShortcutsByCombo(combo, groups = SHORTCUT_GROUPS) {
  if (!combo) return [];
  const source = Array.isArray(groups) ? groups : SHORTCUT_GROUPS;
  const wanted = String(combo).trim().toLowerCase();
  const matches = [];
  for (const group of source) {
    for (const shortcut of Array.isArray(group.shortcuts) ? group.shortcuts : []) {
      if (shortcut.kind !== 'keyboard') continue;
      const keys = Array.isArray(shortcut.keys) ? shortcut.keys : [];
      if (keys.some((key) => String(key).toLowerCase() === wanted)) {
        matches.push(augmentShortcut(shortcut, group));
      }
    }
  }
  return matches;
}

/** Find every gamepad/watch shortcut matching a simulated pad input (e.g. `'LB'`). */
export function matchShortcutsByPadInput(input, groups = SHORTCUT_GROUPS) {
  if (!input) return [];
  const source = Array.isArray(groups) ? groups : SHORTCUT_GROUPS;
  const wanted = String(input).trim().toLowerCase();
  const matches = [];
  for (const group of source) {
    for (const shortcut of Array.isArray(group.shortcuts) ? group.shortcuts : []) {
      if (shortcut.kind !== 'gamepad') continue;
      const pads = Array.isArray(shortcut.padInputs) ? shortcut.padInputs : [];
      if (pads.some((pad) => String(pad).toLowerCase() === wanted)) {
        matches.push(augmentShortcut(shortcut, group));
      }
    }
  }
  return matches;
}

/**
 * Normalize a keyboard event into readable live keycap telemetry.
 * @param {object} evt KeyboardEvent-like object
 * @param {{ groups?: Array }} [options]
 * @returns {{ key: string, code: string, combo: string, matchedShortcut: object|null,
 *   matchedShortcuts: Array, matchedShortcutIds: string[], altKey: boolean, ctrlKey: boolean,
 *   metaKey: boolean, shiftKey: boolean }}
 */
export function normalizeKeyEvent(evt, options = {}) {
  const groups = Array.isArray(options?.groups) ? options.groups : SHORTCUT_GROUPS;
  const empty = {
    key: '',
    code: '',
    combo: '',
    matchedShortcut: null,
    matchedShortcuts: [],
    matchedShortcutIds: [],
    altKey: false,
    ctrlKey: false,
    metaKey: false,
    shiftKey: false,
  };
  if (!evt || typeof evt !== 'object') return empty;

  const code = typeof evt.code === 'string' ? evt.code : '';
  const metaKey = Boolean(evt.metaKey);
  const ctrlKey = Boolean(evt.ctrlKey);
  const altKey = Boolean(evt.altKey);
  const shiftKey = Boolean(evt.shiftKey);

  let rawKey = typeof evt.key === 'string' ? evt.key : '';
  if (!rawKey && code) rawKey = keyFromCode(code);
  const normalizedKey = normalizeKeyName(rawKey);

  let combo = '';
  if (MODIFIER_KEY_NAMES.has(rawKey)) {
    combo = normalizedKey;
  } else if (normalizedKey) {
    const parts = [];
    if (metaKey || ctrlKey) parts.push('Mod');
    if (altKey) parts.push('Alt');
    const shiftedSymbol = shiftKey && normalizedKey.length === 1 && !/[A-Za-z0-9]/.test(normalizedKey);
    if (shiftKey && !shiftedSymbol) parts.push('Shift');
    parts.push(normalizedKey);
    combo = parts.join('+');
  } else {
    const parts = [];
    if (metaKey || ctrlKey) parts.push('Mod');
    if (altKey) parts.push('Alt');
    if (shiftKey) parts.push('Shift');
    combo = parts.join('+');
  }

  const matchedShortcuts = combo ? matchShortcutsByCombo(combo, groups) : [];
  return {
    key: normalizedKey,
    code,
    combo,
    matchedShortcut: matchedShortcuts[0] ?? null,
    matchedShortcuts,
    matchedShortcutIds: matchedShortcuts.map((s) => s.id),
    altKey,
    ctrlKey,
    metaKey,
    shiftKey,
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. Overlay styles
 * ───────────────────────────────────────────────────────────────────────────── */

export const SHORTCUTS_CSS = `
.kso-backdrop {
  position: fixed;
  inset: 0;
  z-index: 9999;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: clamp(12px, 3vw, 32px);
  background:
    radial-gradient(900px 520px at 15% -10%, rgba(255, 75, 95, 0.18), transparent 65%),
    radial-gradient(800px 520px at 95% 110%, rgba(124, 156, 255, 0.16), transparent 60%),
    rgba(4, 6, 12, 0.78);
  backdrop-filter: blur(18px) saturate(140%);
  -webkit-backdrop-filter: blur(18px) saturate(140%);
  color: #f5f7ff;
  font-family: "Inter", "SF Pro Display", ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif;
}
.kso-backdrop[hidden] { display: none; }
.kso-panel {
  width: min(1080px, 100%);
  max-height: min(88vh, 920px);
  display: flex;
  flex-direction: column;
  border-radius: 24px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: linear-gradient(160deg, rgba(18, 22, 34, 0.97), rgba(8, 10, 18, 0.985));
  box-shadow:
    0 34px 90px rgba(0, 0, 0, 0.62),
    0 0 0 1px rgba(255, 75, 95, 0.12) inset,
    0 1px 0 rgba(255, 255, 255, 0.06) inset;
  overflow: hidden;
}
.kso-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 22px 24px 16px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.045), transparent);
}
.kso-kicker {
  font-size: 11px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: #ff8a95;
  margin-bottom: 4px;
}
.kso-title {
  margin: 0;
  font-size: clamp(20px, 2.4vw, 26px);
  font-weight: 680;
  letter-spacing: -0.02em;
  color: #ffffff;
}
.kso-subtitle {
  margin: 4px 0 0;
  font-size: 13px;
  color: rgba(226, 232, 255, 0.62);
}
.kso-header-actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; justify-content: flex-end; }
.kso-platform-toggle {
  display: inline-flex;
  padding: 3px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  background: rgba(255, 255, 255, 0.04);
}
.kso-platform-btn {
  appearance: none;
  border: 0;
  background: transparent;
  color: rgba(226, 232, 255, 0.66);
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  padding: 6px 11px;
  border-radius: 999px;
  cursor: pointer;
  transition: background 140ms ease, color 140ms ease;
}
.kso-platform-btn:hover { color: #fff; }
.kso-platform-btn.is-active {
  background: linear-gradient(135deg, #ff4b5f, #c92a44);
  color: #fff;
  box-shadow: 0 4px 14px rgba(255, 75, 95, 0.35);
}
.kso-close {
  appearance: none;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.05);
  color: #f5f7ff;
  font-size: 15px;
  cursor: pointer;
  transition: background 140ms ease, transform 140ms ease;
}
.kso-close:hover { background: rgba(255, 75, 95, 0.22); transform: rotate(90deg); }
.kso-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 24px;
  flex-wrap: wrap;
  border-bottom: 1px solid rgba(255, 255, 255, 0.07);
}
.kso-filter {
  flex: 1 1 240px;
  min-width: 180px;
  height: 40px;
  padding: 0 14px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.05);
  color: #f5f7ff;
  font: inherit;
  font-size: 13px;
  outline: none;
  transition: border-color 140ms ease, box-shadow 140ms ease;
}
.kso-filter::placeholder { color: rgba(226, 232, 255, 0.42); }
.kso-filter:focus {
  border-color: rgba(255, 75, 95, 0.65);
  box-shadow: 0 0 0 3px rgba(255, 75, 95, 0.18);
}
.kso-tester-pill {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  min-height: 40px;
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  background: rgba(255, 255, 255, 0.04);
  font-size: 12px;
  color: rgba(226, 232, 255, 0.72);
  transition: border-color 140ms ease, background 140ms ease, box-shadow 140ms ease;
}
.kso-tester-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: rgba(226, 232, 255, 0.34);
  transition: background 140ms ease, box-shadow 140ms ease;
}
.kso-tester-pill[data-state="matched"] {
  border-color: rgba(79, 227, 193, 0.6);
  background: rgba(79, 227, 193, 0.12);
  color: #d9fff6;
}
.kso-tester-pill[data-state="matched"] .kso-tester-dot {
  background: #4fe3c1;
  box-shadow: 0 0 12px rgba(79, 227, 193, 0.85);
}
.kso-tester-pill[data-state="gamepad"] {
  border-color: rgba(192, 132, 252, 0.6);
  background: rgba(192, 132, 252, 0.14);
  color: #f3e8ff;
}
.kso-tester-pill[data-state="gamepad"] .kso-tester-dot {
  background: #c084fc;
  box-shadow: 0 0 12px rgba(192, 132, 252, 0.85);
}
.kso-tester-pill[data-state="unmatched"] .kso-tester-dot { background: rgba(255, 138, 92, 0.85); }
.kso-tester-label { white-space: nowrap; }
.kso-tester-combo {
  font-family: "SF Mono", "JetBrains Mono", ui-monospace, monospace;
  font-size: 11px;
  font-weight: 700;
  padding: 3px 8px;
  border-radius: 7px;
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}
.kso-tester-match { color: rgba(226, 232, 255, 0.58); white-space: nowrap; }
.kso-gamepad-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 0 24px 12px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.07);
  font-size: 11px;
  color: rgba(226, 232, 255, 0.48);
}
.kso-gamepad-chip {
  appearance: none;
  border: 1px solid rgba(192, 132, 252, 0.28);
  background: rgba(192, 132, 252, 0.08);
  color: #e9d5ff;
  font: inherit;
  font-size: 11px;
  font-weight: 600;
  padding: 5px 10px;
  border-radius: 999px;
  cursor: pointer;
  transition: background 140ms ease, border-color 140ms ease;
}
.kso-gamepad-chip:hover { background: rgba(192, 132, 252, 0.22); border-color: rgba(192, 132, 252, 0.55); }
.kso-scroll {
  overflow-y: auto;
  padding: 18px 24px 22px;
  display: flex;
  flex-direction: column;
  gap: 18px;
  scrollbar-width: thin;
  scrollbar-color: rgba(255, 255, 255, 0.16) transparent;
}
.kso-group[hidden] { display: none; }
.kso-group-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 8px;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: rgba(226, 232, 255, 0.62);
}
.kso-group-icon {
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.06);
  color: var(--kso-accent, #ff4b5f);
  font-size: 13px;
}
.kso-group-count {
  margin-left: auto;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0;
  color: rgba(226, 232, 255, 0.42);
}
.kso-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 5px; }
.kso-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 9px 12px;
  border-radius: 12px;
  border: 1px solid transparent;
  background: rgba(255, 255, 255, 0.025);
  transition: background 130ms ease, border-color 130ms ease, box-shadow 130ms ease, transform 130ms ease;
}
.kso-row:hover { background: rgba(255, 255, 255, 0.055); }
.kso-row[hidden] { display: none; }
.kso-row.is-active {
  border-color: rgba(79, 227, 193, 0.55);
  background: linear-gradient(90deg, rgba(79, 227, 193, 0.16), rgba(79, 227, 193, 0.04));
  box-shadow: 0 0 0 1px rgba(79, 227, 193, 0.16), 0 8px 24px rgba(79, 227, 193, 0.12);
  transform: translateX(2px);
}
.kso-row-icon {
  width: 28px;
  height: 28px;
  flex: 0 0 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 9px;
  background: rgba(255, 255, 255, 0.05);
  color: var(--kso-accent, #ff4b5f);
  font-size: 13px;
}
.kso-row-copy { display: flex; flex-direction: column; gap: 1px; min-width: 0; flex: 1 1 auto; }
.kso-row-label { font-size: 13.5px; font-weight: 600; color: #f8faff; }
.kso-row-desc { font-size: 11.5px; color: rgba(226, 232, 255, 0.5); }
.kso-keycap {
  flex: 0 0 auto;
  font-family: "SF Mono", "JetBrains Mono", ui-monospace, monospace;
  font-size: 11.5px;
  font-weight: 700;
  padding: 5px 9px;
  border-radius: 8px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  border-bottom-width: 2px;
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.11), rgba(255, 255, 255, 0.045));
  color: #fff;
  white-space: nowrap;
}
.kso-kind-badge {
  flex: 0 0 auto;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.06em;
  text-transform: uppercase;
  padding: 3px 7px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  color: rgba(226, 232, 255, 0.6);
}
.kso-kind-gesture .kso-kind-badge { color: #8ff5e2; border-color: rgba(79, 227, 193, 0.3); }
.kso-kind-gamepad .kso-kind-badge { color: #dcc4ff; border-color: rgba(192, 132, 252, 0.3); }
.kso-empty {
  padding: 30px 16px;
  text-align: center;
  color: rgba(226, 232, 255, 0.55);
  font-size: 13px;
  border: 1px dashed rgba(255, 255, 255, 0.14);
  border-radius: 14px;
}
.kso-empty[hidden] { display: none; }
.kso-footer {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  padding: 11px 24px;
  border-top: 1px solid rgba(255, 255, 255, 0.08);
  background: rgba(255, 255, 255, 0.02);
  font-size: 11.5px;
  color: rgba(226, 232, 255, 0.5);
}
.kso-footer kbd {
  font-family: "SF Mono", "JetBrains Mono", ui-monospace, monospace;
  font-size: 10.5px;
  font-weight: 700;
  padding: 2px 6px;
  margin-right: 4px;
  border-radius: 5px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  background: rgba(255, 255, 255, 0.07);
  color: #fff;
}
.kso-status { margin-left: auto; color: rgba(226, 232, 255, 0.6); }
@media (max-width: 640px) {
  .kso-header { flex-direction: column; padding: 18px 16px 12px; }
  .kso-header-actions { width: 100%; justify-content: space-between; }
  .kso-toolbar, .kso-gamepad-bar, .kso-scroll, .kso-footer { padding-left: 16px; padding-right: 16px; }
  .kso-row-desc { display: none; }
  .kso-tester-match { display: none; }
}
`;

/** Inject the overlay stylesheet once into a document. Safe no-op without a DOM. */
export function ensureShortcutsStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(SHORTCUTS_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = SHORTCUTS_STYLE_ID;
    style.setAttribute?.('data-kso-styles', '');
    style.textContent = SHORTCUTS_CSS;
    const target = doc.head || doc.documentElement || doc.body;
    if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. DOM helpers (kept defensive so minimal mock documents work in tests)
 * ───────────────────────────────────────────────────────────────────────────── */

function createEl(doc, tag, { className, attrs, text } = {}) {
  const el = doc.createElement(tag);
  if (className) {
    el.className = className;
    el.setAttribute?.('class', className);
  }
  if (attrs) {
    for (const [key, value] of Object.entries(attrs)) {
      if (value === undefined || value === null) continue;
      if (typeof el.setAttribute === 'function') el.setAttribute(key, String(value));
      else el[key] = value;
    }
  }
  if (text !== undefined && text !== null) el.textContent = String(text);
  return el;
}

function setAttr(el, name, value) {
  if (!el) return;
  if (typeof el.setAttribute === 'function') el.setAttribute(name, String(value));
  else el[name] = value;
}

function getAttr(el, name) {
  if (!el) return null;
  if (typeof el.getAttribute === 'function') return el.getAttribute(name);
  return el[name] ?? null;
}

function addClass(el, name) {
  if (!el) return;
  if (el.classList && typeof el.classList.add === 'function') {
    el.classList.add(name);
    return;
  }
  const parts = new Set(String(el.className ?? '').split(/\s+/).filter(Boolean));
  parts.add(name);
  el.className = [...parts].join(' ');
}

function removeClass(el, name) {
  if (!el) return;
  if (el.classList && typeof el.classList.remove === 'function') {
    el.classList.remove(name);
    return;
  }
  const parts = String(el.className ?? '')
    .split(/\s+/)
    .filter((part) => part && part !== name);
  el.className = parts.join(' ');
}

function hasClass(el, name) {
  if (!el) return false;
  if (el.classList && typeof el.classList.contains === 'function') return el.classList.contains(name);
  return String(el.className ?? '')
    .split(/\s+/)
    .includes(name);
}

function nodeContains(container, node) {
  if (!container || !node) return false;
  if (container === node) return true;
  if (typeof container.contains === 'function') return container.contains(node);
  let cursor = node.parentNode ?? null;
  let depth = 0;
  while (cursor && depth < 64) {
    if (cursor === container) return true;
    cursor = cursor.parentNode ?? null;
    depth += 1;
  }
  return false;
}

const KIND_BADGE = {
  keyboard: 'Keys',
  gesture: 'Bare-hand',
  gamepad: 'Gamepad',
};

/* ─────────────────────────────────────────────────────────────────────────────
 * 5. Interactive mount
 * ───────────────────────────────────────────────────────────────────────────── */

/**
 * Mount the `?` Spatial Shortcuts Cheat Sheet & Live Input Visualizer.
 * @param {{
 *   document?: Document,
 *   container?: Element,
 *   groups?: Array,
 *   platform?: string,
 *   filter?: string,
 *   initialOpen?: boolean,
 *   open?: boolean,
 *   onOpen?: Function,
 *   onClose?: Function,
 *   onInput?: Function,
 * }} [options]
 * @returns {null | {
 *   open: Function, close: Function, toggle: Function, isOpen: Function,
 *   setFilter: Function, setPlatform: Function, getState: Function, destroy: Function
 * }}
 */
export function mountShortcutsOverlay(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const doc = opts.document || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const groups = Array.isArray(opts.groups) && opts.groups.length > 0 ? opts.groups : SHORTCUT_GROUPS;
  const totalShortcuts = groups.reduce(
    (sum, group) => sum + (Array.isArray(group.shortcuts) ? group.shortcuts.length : 0),
    0,
  );

  const state = {
    open: false,
    filter: String(opts.filter ?? ''),
    platform: normalizePlatform(opts.platform ?? DEFAULT_PLATFORM),
    lastInput: null,
    lastGamepadInput: null,
    activeShortcutIds: [],
    visibleIds: [],
    lastFocused: null,
  };
  let destroyed = false;

  const listeners = [];
  const listen = (node, type, handler) => {
    if (!node || typeof node.addEventListener !== 'function') return;
    node.addEventListener(type, handler);
    listeners.push({ node, type, handler });
  };

  // Styles (track whether this mount created them so destroy can clean up).
  let createdStyle = null;
  try {
    const preexisting =
      typeof doc.getElementById === 'function' ? doc.getElementById(SHORTCUTS_STYLE_ID) : null;
    const styleEl = ensureShortcutsStyles(doc);
    if (!preexisting && styleEl) createdStyle = styleEl;
  } catch {
    createdStyle = null;
  }

  /* ── Build overlay DOM ─────────────────────────────────────────────────── */

  const backdrop = createEl(doc, 'div', {
    className: 'kso-backdrop',
    attrs: {
      'data-kso': 'backdrop',
      role: 'presentation',
      'aria-hidden': 'true',
    },
  });
  backdrop.hidden = true;

  const panel = createEl(doc, 'section', {
    className: 'kso-panel',
    attrs: {
      role: 'dialog',
      'aria-modal': 'true',
      'aria-label': 'Blood Aura Spatial Shortcuts and Input Visualizer',
      tabindex: '-1',
    },
  });

  // Header
  const header = createEl(doc, 'header', { className: 'kso-header' });
  const titleWrap = createEl(doc, 'div', { className: 'kso-title-wrap' });
  titleWrap.appendChild(createEl(doc, 'div', { className: 'kso-kicker', text: 'Blood Aura · Spatial OS' }));
  titleWrap.appendChild(createEl(doc, 'h2', { className: 'kso-title', text: 'Shortcuts & Input Visualizer' }));
  titleWrap.appendChild(
    createEl(doc, 'p', {
      className: 'kso-subtitle',
      text: 'Keyboard, 26-joint bare-hand gestures, gamepad & watch crown — press any key to test.',
    }),
  );

  const headerActions = createEl(doc, 'div', { className: 'kso-header-actions' });
  const platformToggle = createEl(doc, 'div', {
    className: 'kso-platform-toggle',
    attrs: { role: 'group', 'aria-label': 'Keycap platform' },
  });
  const platformButtons = [];
  for (const option of PLATFORM_OPTIONS) {
    const btn = createEl(doc, 'button', {
      className: 'kso-platform-btn',
      attrs: {
        type: 'button',
        'data-platform': option.id,
        'aria-pressed': 'false',
      },
      text: option.label,
    });
    listen(btn, 'click', () => setPlatform(option.id));
    platformButtons.push(btn);
    platformToggle.appendChild(btn);
  }
  const closeButton = createEl(doc, 'button', {
    className: 'kso-close',
    attrs: { type: 'button', 'data-kso': 'close', 'aria-label': 'Close shortcuts overlay' },
    text: '✕',
  });
  listen(closeButton, 'click', () => close({ reason: 'button' }));
  headerActions.appendChild(platformToggle);
  headerActions.appendChild(closeButton);
  header.appendChild(titleWrap);
  header.appendChild(headerActions);

  // Toolbar: filter + live tester pill
  const toolbar = createEl(doc, 'div', { className: 'kso-toolbar' });
  const filterInput = createEl(doc, 'input', {
    className: 'kso-filter',
    attrs: {
      type: 'search',
      'data-kso': 'filter',
      placeholder: 'Filter shortcuts — try “pinch”, “voice”, “Mod+K”…',
      'aria-label': 'Filter shortcuts',
      autocomplete: 'off',
      spellcheck: 'false',
    },
  });
  filterInput.value = state.filter;
  listen(filterInput, 'input', () => setFilter(filterInput.value));

  const testerPill = createEl(doc, 'div', {
    className: 'kso-tester-pill',
    attrs: {
      'data-kso': 'tester',
      'data-state': 'idle',
      'aria-live': 'polite',
    },
  });
  const testerDot = createEl(doc, 'span', { className: 'kso-tester-dot', attrs: { 'aria-hidden': 'true' } });
  const testerLabel = createEl(doc, 'span', { className: 'kso-tester-label', text: 'Press any key…' });
  const testerCombo = createEl(doc, 'span', { className: 'kso-tester-combo', text: '—' });
  const testerMatch = createEl(doc, 'span', { className: 'kso-tester-match', text: 'Key & Gamepad Press Tester' });
  testerPill.appendChild(testerDot);
  testerPill.appendChild(testerLabel);
  testerPill.appendChild(testerCombo);
  testerPill.appendChild(testerMatch);
  toolbar.appendChild(filterInput);
  toolbar.appendChild(testerPill);

  // Gamepad / watch watch-crown simulator chips
  const gamepadBar = createEl(doc, 'div', { className: 'kso-gamepad-bar' });
  gamepadBar.appendChild(createEl(doc, 'span', { text: 'Simulate gamepad & crown:' }));
  const gamepadChips = [];
  for (const testInput of GAMEPAD_TEST_INPUTS) {
    const chip = createEl(doc, 'button', {
      className: 'kso-gamepad-chip',
      attrs: {
        type: 'button',
        'data-gamepad-input': testInput.input,
        'aria-label': `Test ${testInput.label}`,
      },
      text: testInput.label,
    });
    listen(chip, 'click', () => applyGamepadInput(testInput.input));
    gamepadChips.push(chip);
    gamepadBar.appendChild(chip);
  }

  // Scrollable groups
  const scroll = createEl(doc, 'div', { className: 'kso-scroll' });
  const rowEntries = new Map(); // shortcut.id -> { row, keycap, shortcut, group }
  const groupEntries = new Map(); // group.id -> { section, count, group }

  for (const group of groups) {
    const section = createEl(doc, 'section', {
      className: 'kso-group',
      attrs: { 'data-group-id': group.id ?? '', 'data-group-title': group.title ?? '' },
    });
    if (group.accent) section.style?.setProperty?.('--kso-accent', group.accent);

    const head = createEl(doc, 'h3', { className: 'kso-group-head' });
    const icon = createEl(doc, 'span', { className: 'kso-group-icon', text: group.icon || '•' });
    if (group.accent) icon.style?.setProperty?.('--kso-accent', group.accent);
    const titleText = createEl(doc, 'span', { className: 'kso-group-title', text: group.title ?? '' });
    const count = createEl(doc, 'span', {
      className: 'kso-group-count',
      attrs: { 'data-kso': 'group-count' },
      text: String(Array.isArray(group.shortcuts) ? group.shortcuts.length : 0),
    });
    head.appendChild(icon);
    head.appendChild(titleText);
    head.appendChild(count);
    section.appendChild(head);

    const list = createEl(doc, 'ul', { className: 'kso-list' });
    for (const shortcut of Array.isArray(group.shortcuts) ? group.shortcuts : []) {
      const row = createEl(doc, 'li', {
        className: `kso-row kso-kind-${shortcut.kind || 'keyboard'}`,
        attrs: {
          'data-shortcut-id': shortcut.id ?? '',
          'data-kind': shortcut.kind || 'keyboard',
          'data-keys': Array.isArray(shortcut.keys) ? shortcut.keys.join(' ') : '',
          'data-combo': shortcut.combo ?? '',
        },
      });
      if (group.accent) row.style?.setProperty?.('--kso-accent', group.accent);

      const rowIcon = createEl(doc, 'span', {
        className: 'kso-row-icon',
        attrs: { 'aria-hidden': 'true' },
        text: group.icon || '•',
      });
      const copy = createEl(doc, 'span', { className: 'kso-row-copy' });
      copy.appendChild(createEl(doc, 'span', { className: 'kso-row-label', text: shortcut.label ?? '' }));
      if (shortcut.description) {
        copy.appendChild(createEl(doc, 'span', { className: 'kso-row-desc', text: shortcut.description }));
      }
      const keycap = createEl(doc, 'kbd', {
        className: 'kso-keycap',
        attrs: { 'data-kso': 'keycap' },
      });
      const badge = createEl(doc, 'span', {
        className: 'kso-kind-badge',
        text: KIND_BADGE[shortcut.kind] || 'Input',
      });

      row.appendChild(rowIcon);
      row.appendChild(copy);
      row.appendChild(keycap);
      row.appendChild(badge);
      if (typeof shortcut.id === 'string') {
        rowEntries.set(shortcut.id, { row, keycap, shortcut, group });
      }
      list.appendChild(row);
    }
    section.appendChild(list);
    if (typeof group.id === 'string') groupEntries.set(group.id, { section, count, group });
    scroll.appendChild(section);
  }

  const emptyState = createEl(doc, 'div', {
    className: 'kso-empty',
    attrs: { 'data-kso': 'empty' },
    text: 'No shortcuts match that filter. Try “voice”, “pinch”, or “dimming”.',
  });
  emptyState.hidden = true;
  scroll.appendChild(emptyState);

  // Footer
  const footer = createEl(doc, 'footer', { className: 'kso-footer' });
  const hintToggle = createEl(doc, 'span', { className: 'kso-hint' });
  hintToggle.appendChild(createEl(doc, 'kbd', { text: '?' }));
  hintToggle.appendChild(createEl(doc, 'span', { text: 'open / close' }));
  const hintClose = createEl(doc, 'span', { className: 'kso-hint' });
  hintClose.appendChild(createEl(doc, 'kbd', { text: 'Esc' }));
  hintClose.appendChild(createEl(doc, 'span', { text: 'close overlay' }));
  const status = createEl(doc, 'span', {
    className: 'kso-status',
    attrs: { 'data-kso': 'status' },
  });
  footer.appendChild(hintToggle);
  footer.appendChild(hintClose);
  footer.appendChild(status);

  panel.appendChild(header);
  panel.appendChild(toolbar);
  panel.appendChild(gamepadBar);
  panel.appendChild(scroll);
  panel.appendChild(footer);
  backdrop.appendChild(panel);

  const mountTarget = opts.container || doc.body || doc.documentElement;
  if (mountTarget && typeof mountTarget.appendChild === 'function') {
    mountTarget.appendChild(backdrop);
  }

  /* ── Render helpers ───────────────────────────────────────────────────── */

  function applyPlatform() {
    for (const { keycap, shortcut } of rowEntries.values()) {
      keycap.textContent = displayShortcutCombo(shortcut, state.platform);
    }
    for (const btn of platformButtons) {
      const isActive = getAttr(btn, 'data-platform') === state.platform;
      setAttr(btn, 'aria-pressed', isActive ? 'true' : 'false');
      if (isActive) addClass(btn, 'is-active');
      else removeClass(btn, 'is-active');
    }
  }

  function applyFilter() {
    const filtered = filterShortcuts(groups, state.filter);
    const visible = new Set();
    for (const group of filtered) {
      for (const shortcut of group.shortcuts) {
        if (typeof shortcut.id === 'string') visible.add(shortcut.id);
      }
    }
    state.visibleIds = [...visible];

    for (const [id, entry] of rowEntries) {
      const isVisible = visible.has(id);
      entry.row.hidden = !isVisible;
      setAttr(entry.row, 'aria-hidden', isVisible ? 'false' : 'true');
      if (isVisible) removeClass(entry.row, 'is-filtered-out');
      else addClass(entry.row, 'is-filtered-out');
    }
    for (const { section, count, group } of groupEntries.values()) {
      const visibleInGroup = (Array.isArray(group.shortcuts) ? group.shortcuts : []).filter(
        (s) => typeof s.id === 'string' && visible.has(s.id),
      ).length;
      const showGroup = visibleInGroup > 0;
      section.hidden = !showGroup;
      setAttr(section, 'aria-hidden', showGroup ? 'false' : 'true');
      count.textContent = String(visibleInGroup);
    }
    emptyState.hidden = visible.size > 0;
    status.textContent = state.filter.trim()
      ? `Showing ${visible.size} of ${totalShortcuts} shortcuts`
      : `${totalShortcuts} shortcuts · 5 input channels`;
  }

  function clearActiveRows() {
    for (const { row } of rowEntries.values()) {
      removeClass(row, 'is-active');
      setAttr(row, 'data-active', 'false');
    }
  }

  function applyActiveRows() {
    clearActiveRows();
    for (const id of state.activeShortcutIds) {
      const entry = rowEntries.get(id);
      if (!entry) continue;
      addClass(entry.row, 'is-active');
      setAttr(entry.row, 'data-active', 'true');
    }
  }

  function updateTesterVisual() {
    const activeIds = state.activeShortcutIds;
    const firstActive = activeIds.length > 0 ? rowEntries.get(activeIds[0])?.shortcut : null;

    if (state.lastGamepadInput) {
      setAttr(testerPill, 'data-state', activeIds.length > 0 ? 'gamepad' : 'unmatched');
      testerLabel.textContent = `Gamepad ${state.lastGamepadInput}`;
      testerCombo.textContent = state.lastGamepadInput;
      testerMatch.textContent = firstActive ? `→ ${firstActive.label}` : 'No shortcut bound';
    } else if (state.lastInput) {
      const telemetry = state.lastInput;
      const hasMatch = activeIds.length > 0;
      setAttr(testerPill, 'data-state', hasMatch ? 'matched' : 'unmatched');
      testerLabel.textContent = telemetry.key
        ? `Key ${telemetry.key}${telemetry.code ? ` · ${telemetry.code}` : ''}`
        : 'Press any key…';
      const formatted = telemetry.combo
        ? formatKeyCombo(telemetry.combo, { platform: state.platform })
        : '';
      testerCombo.textContent = formatted || '—';
      testerMatch.textContent = firstActive
        ? `→ ${firstActive.label}`
        : telemetry.combo
          ? 'No shortcut bound'
          : 'Key & Gamepad Press Tester';
    } else {
      setAttr(testerPill, 'data-state', 'idle');
      testerLabel.textContent = 'Press any key…';
      testerCombo.textContent = '—';
      testerMatch.textContent = 'Key & Gamepad Press Tester';
    }

    if (activeIds.length > 0) addClass(testerPill, 'is-matched');
    else removeClass(testerPill, 'is-matched');
    applyActiveRows();
  }

  /* ── Public actions ───────────────────────────────────────────────────── */

  function open(detail = {}) {
    if (destroyed || state.open) return false;
    state.open = true;
    const active = doc.activeElement || null;
    state.lastFocused = active && !nodeContains(backdrop, active) ? active : null;
    backdrop.hidden = false;
    setAttr(backdrop, 'aria-hidden', 'false');
    addClass(backdrop, 'is-open');
    updateTesterVisual();
    try {
      panel.focus?.();
    } catch {
      /* ignore focus restrictions */
    }
    if (typeof opts.onOpen === 'function') opts.onOpen(getState(), detail);
    return true;
  }

  function close(detail = {}) {
    if (destroyed || !state.open) return false;
    state.open = false;
    backdrop.hidden = true;
    setAttr(backdrop, 'aria-hidden', 'true');
    removeClass(backdrop, 'is-open');
    state.activeShortcutIds = [];
    state.lastGamepadInput = null;
    clearActiveRows();
    const restore = state.lastFocused;
    state.lastFocused = null;
    try {
      const active = doc.activeElement;
      if (active && nodeContains(backdrop, active)) active.blur?.();
    } catch {
      /* noop */
    }
    if (restore && typeof restore.focus === 'function') {
      try {
        restore.focus();
      } catch {
        /* ignore */
      }
    }
    if (typeof opts.onClose === 'function') opts.onClose(getState(), detail);
    return true;
  }

  function toggle() {
    if (destroyed) return false;
    if (state.open) close({ reason: 'toggle' });
    else open({ reason: 'toggle' });
    return state.open;
  }

  function isOpen() {
    return !destroyed && state.open;
  }

  function setFilter(query) {
    if (destroyed) return state.filter;
    const next = String(query ?? '');
    state.filter = next;
    if (filterInput.value !== next) filterInput.value = next;
    applyFilter();
    return state.filter;
  }

  function setPlatform(platform) {
    if (destroyed) return state.platform;
    state.platform = normalizePlatform(platform);
    applyPlatform();
    if (state.lastInput) updateTesterVisual();
    return state.platform;
  }

  function getState() {
    const lastInput = state.lastInput
      ? {
          ...state.lastInput,
          matchedShortcuts: Array.isArray(state.lastInput.matchedShortcuts)
            ? state.lastInput.matchedShortcuts.slice()
            : [],
          matchedShortcutIds: Array.isArray(state.lastInput.matchedShortcutIds)
            ? state.lastInput.matchedShortcutIds.slice()
            : [],
        }
      : null;
    return {
      open: !destroyed && state.open,
      filter: state.filter,
      platform: state.platform,
      lastInput,
      lastGamepadInput: state.lastGamepadInput,
      activeShortcutIds: state.activeShortcutIds.slice(),
      visibleShortcutIds: state.visibleIds.slice(),
      visibleCount: state.visibleIds.length,
      totalShortcuts,
      destroyed,
    };
  }

  function applyGamepadInput(input) {
    if (destroyed) return;
    const matches = matchShortcutsByPadInput(input, groups);
    state.lastInput = null;
    state.lastGamepadInput = String(input);
    state.activeShortcutIds = matches.map((s) => s.id);
    updateTesterVisual();
    if (typeof opts.onInput === 'function') {
      opts.onInput({ type: 'gamepad', input: String(input), matchedShortcutIds: state.activeShortcutIds.slice() });
    }
  }

  function handleKeydown(evt) {
    if (destroyed || !evt) return;
    const activeEl = doc.activeElement ?? null;
    if (isEditableTarget(evt.target) || isEditableTarget(activeEl)) return;

    const telemetry = normalizeKeyEvent(evt, { groups });
    if (!telemetry.key && !telemetry.combo) return;

    state.lastInput = telemetry;
    state.lastGamepadInput = null;
    state.activeShortcutIds = telemetry.matchedShortcutIds.slice();

    if (typeof opts.onInput === 'function') {
      opts.onInput({
        type: 'key',
        input: telemetry,
        matchedShortcutIds: state.activeShortcutIds.slice(),
      });
    }

    if (telemetry.combo === '?') {
      if (evt.repeat) return;
      if (typeof evt.preventDefault === 'function') evt.preventDefault();
      if (state.open) close({ reason: 'keyboard' });
      else open({ reason: 'keyboard' });
    } else if (telemetry.combo === 'Esc' && state.open) {
      if (typeof evt.preventDefault === 'function') evt.preventDefault();
      close({ reason: 'keyboard' });
    }

    if (state.open) updateTesterVisual();
  }

  function handleBackdropClick(evt) {
    if (destroyed || !evt) return;
    if (evt.target === backdrop) close({ reason: 'backdrop' });
  }

  const handleEscapeFromFilter = (evt) => {
    if (destroyed || !evt) return;
    if (evt.key === 'Escape' || evt.key === 'Esc') {
      if (typeof evt.preventDefault === 'function') evt.preventDefault();
      filterInput.blur?.();
      close({ reason: 'filter-escape' });
    }
  };

  /* ── Wire up & initial paint ──────────────────────────────────────────── */

  listen(doc, 'keydown', handleKeydown);
  listen(backdrop, 'click', handleBackdropClick);
  listen(filterInput, 'keydown', handleEscapeFromFilter);

  applyPlatform();
  applyFilter();
  updateTesterVisual();

  const initialOpen = Boolean(opts.initialOpen ?? opts.open);
  if (initialOpen) open({ reason: 'initial' });

  /* ── Destroy ──────────────────────────────────────────────────────────── */

  function destroy() {
    if (destroyed) return;
    destroyed = true;
    const restore = state.open ? state.lastFocused : null;
    state.open = false;
    state.lastFocused = null;
    state.activeShortcutIds = [];
    for (const { node, type, handler } of listeners) {
      if (node && typeof node.removeEventListener === 'function') {
        node.removeEventListener(type, handler);
      }
    }
    listeners.length = 0;
    try {
      if (backdrop.parentNode && typeof backdrop.parentNode.removeChild === 'function') {
        backdrop.parentNode.removeChild(backdrop);
      } else if (typeof backdrop.remove === 'function') {
        backdrop.remove();
      }
    } catch {
      /* noop */
    }
    try {
      if (createdStyle && createdStyle.parentNode && typeof createdStyle.parentNode.removeChild === 'function') {
        createdStyle.parentNode.removeChild(createdStyle);
      } else if (createdStyle && typeof createdStyle.remove === 'function') {
        createdStyle.remove();
      }
    } catch {
      /* noop */
    }
    if (restore && typeof restore.focus === 'function') {
      try {
        restore.focus();
      } catch {
        /* ignore */
      }
    }
    createdStyle = null;
  }

  return {
    open,
    close,
    toggle,
    isOpen,
    setFilter,
    setPlatform,
    getState,
    destroy,
    // Extra convenience hooks (non-breaking additions for tests/embedders).
    triggerGamepadInput: applyGamepadInput,
  };
}

export default mountShortcutsOverlay;
