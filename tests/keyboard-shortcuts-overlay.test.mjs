// Blood Aura — `?` Spatial Shortcuts Cheat Sheet & Live Input Visualizer tests.
// Covers the frozen shortcut catalogue, filtering, platform-aware keycap formatting,
// keyboard event normalization/matching, editable-target guard, style injection and the
// full mount/open/close/filter/platform/live-tester/gamepad/destroy lifecycle on a mock DOM.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import mountShortcutsOverlay, {
  SHORTCUT_GROUPS,
  SHORTCUT_GROUP_ORDER,
  ALL_SHORTCUTS,
  PLATFORM_OPTIONS,
  GAMEPAD_TEST_INPUTS,
  DEFAULT_PLATFORM,
  SHORTCUTS_STYLE_ID,
  SHORTCUTS_CSS,
  normalizePlatform,
  formatKeyCombo,
  displayShortcutCombo,
  getShortcutById,
  filterShortcuts,
  isEditableTarget,
  matchShortcutsByCombo,
  matchShortcutsByPadInput,
  normalizeKeyEvent,
  ensureShortcutsStyles,
} from '../site/js/keyboard-shortcuts-overlay.js';

const HERE = dirname(fileURLToPath(import.meta.url));
const MODULE_PATH = resolve(HERE, '../site/js/keyboard-shortcuts-overlay.js');

/* ─────────────────────────────────────────────────────────────────────────────
 * Minimal mock DOM
 * ───────────────────────────────────────────────────────────────────────────── */

class FakeClassList {
  constructor(el) {
    this._el = el;
  }
  add(...names) {
    for (const name of names) if (name) this._el._classes.add(String(name));
  }
  remove(...names) {
    for (const name of names) this._el._classes.delete(String(name));
  }
  contains(name) {
    return this._el._classes.has(String(name));
  }
  toggle(name, force) {
    const shouldAdd = force === undefined ? !this.contains(name) : Boolean(force);
    if (shouldAdd) this.add(name);
    else this.remove(name);
    return shouldAdd;
  }
}

class FakeElement {
  constructor(tag, doc) {
    this.tagName = String(tag).toUpperCase();
    this.nodeName = this.tagName;
    this.nodeType = 1;
    this.ownerDocument = doc;
    this.children = [];
    this.parentNode = null;
    this.attributes = new Map();
    this._listeners = new Map();
    this._classes = new Set();
    this.classList = new FakeClassList(this);
    this.style = {
      setProperty() {},
      removeProperty() {},
    };
    this.hidden = false;
    this.value = '';
    this.textContent = '';
    this.id = '';
  }
  get parentElement() {
    return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null;
  }
  get className() {
    return [...this._classes].join(' ');
  }
  set className(value) {
    this._classes = new Set(
      String(value ?? '')
        .split(/\s+/)
        .filter(Boolean),
    );
  }
  appendChild(child) {
    if (child.parentNode && typeof child.parentNode.removeChild === 'function') {
      child.parentNode.removeChild(child);
    }
    child.parentNode = this;
    this.children.push(child);
    return child;
  }
  removeChild(child) {
    const index = this.children.indexOf(child);
    if (index >= 0) this.children.splice(index, 1);
    child.parentNode = null;
    return child;
  }
  remove() {
    if (this.parentNode) this.parentNode.removeChild(this);
  }
  setAttribute(name, value) {
    const key = String(name);
    const val = String(value);
    this.attributes.set(key, val);
    if (key === 'class') this.className = val;
    if (key === 'id') this.id = val;
  }
  getAttribute(name) {
    return this.attributes.has(name) ? this.attributes.get(name) : null;
  }
  hasAttribute(name) {
    return this.attributes.has(name);
  }
  addEventListener(type, handler) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(handler);
  }
  removeEventListener(type, handler) {
    const list = this._listeners.get(type);
    if (!list) return;
    const index = list.indexOf(handler);
    if (index >= 0) list.splice(index, 1);
  }
  listenerCount(type) {
    return (this._listeners.get(type) || []).length;
  }
  dispatchEvent(evt) {
    if (evt.target === undefined || evt.target === null) evt.target = this;
    evt.currentTarget = this;
    const list = (this._listeners.get(evt.type) || []).slice();
    for (const handler of list) handler(evt);
    if (evt.bubbles && this.parentNode && typeof this.parentNode.dispatchEvent === 'function') {
      this.parentNode.dispatchEvent(evt);
    }
    return !evt.defaultPrevented;
  }
  focus() {
    this.ownerDocument.activeElement = this;
  }
  blur() {
    if (this.ownerDocument.activeElement === this) {
      this.ownerDocument.activeElement = this.ownerDocument.body;
    }
  }
  click() {
    return this.dispatchEvent({ type: 'click', bubbles: true, target: this });
  }
}

class FakeDocument {
  constructor() {
    this.nodeType = 9;
    this._listeners = new Map();
    this.documentElement = new FakeElement('html', this);
    this.head = new FakeElement('head', this);
    this.body = new FakeElement('body', this);
    this.documentElement.appendChild(this.head);
    this.documentElement.appendChild(this.body);
    this.documentElement.parentNode = this;
    this.activeElement = this.body;
  }
  createElement(tag) {
    return new FakeElement(tag, this);
  }
  addEventListener(type, handler) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(handler);
  }
  removeEventListener(type, handler) {
    const list = this._listeners.get(type);
    if (!list) return;
    const index = list.indexOf(handler);
    if (index >= 0) list.splice(index, 1);
  }
  listenerCount(type) {
    return (this._listeners.get(type) || []).length;
  }
  dispatchEvent(evt) {
    if (evt.target === undefined || evt.target === null) evt.target = this;
    evt.currentTarget = this;
    const list = (this._listeners.get(evt.type) || []).slice();
    for (const handler of list) handler(evt);
    return !evt.defaultPrevented;
  }
  getElementById(id) {
    let found = null;
    const visit = (node) => {
      if (found || !node) return;
      if (node.id === id) {
        found = node;
        return;
      }
      for (const child of node.children || []) visit(child);
    };
    visit(this.documentElement);
    return found;
  }
  dispatchKey({
    key = '',
    code = '',
    target = this.body,
    metaKey = false,
    ctrlKey = false,
    altKey = false,
    shiftKey = false,
    repeat = false,
  } = {}) {
    const evt = {
      type: 'keydown',
      key,
      code,
      target,
      metaKey,
      ctrlKey,
      altKey,
      shiftKey,
      repeat,
      defaultPrevented: false,
      preventDefault() {
        this.defaultPrevented = true;
      },
    };
    if (target && typeof target.dispatchEvent === 'function') {
      evt.bubbles = true;
      target.dispatchEvent(evt);
    } else {
      this.dispatchEvent(evt);
    }
    return evt;
  }
}

const findAll = (root, predicate) => {
  const out = [];
  const visit = (node) => {
    if (!node) return;
    if (predicate(node)) out.push(node);
    for (const child of node.children || []) visit(child);
  };
  visit(root);
  return out;
};
const byClass = (root, cls) => findAll(root, (n) => Boolean(n.classList?.contains(cls)));
const byAttr = (root, name, value) =>
  findAll(root, (n) => typeof n.getAttribute === 'function' && n.getAttribute(name) === value);
const rowFor = (root, id) => byAttr(root, 'data-shortcut-id', id)[0] || null;
const keycapFor = (root, id) => {
  const row = rowFor(root, id);
  return row ? byClass(row, 'kso-keycap')[0] : null;
};
const mount = (extra = {}) => {
  const doc = extra.document || new FakeDocument();
  const controller = mountShortcutsOverlay({ document: doc, ...extra });
  return { doc, controller, root: doc.documentElement };
};

const key = (partial) => ({
  key: '',
  code: '',
  metaKey: false,
  ctrlKey: false,
  altKey: false,
  shiftKey: false,
  ...partial,
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. Module hygiene & catalogue
 * ───────────────────────────────────────────────────────────────────────────── */

test('module file exists, is non-trivial and default-exports the mount function', () => {
  assert.ok(existsSync(MODULE_PATH));
  assert.ok(statSync(MODULE_PATH).size > 4000);
  const source = readFileSync(MODULE_PATH, 'utf8');
  assert.match(source, /export function mountShortcutsOverlay/);
  assert.match(source, /export const SHORTCUT_GROUPS/);
  assert.equal(typeof mountShortcutsOverlay, 'function');
  assert.equal(DEFAULT_PLATFORM, 'mac');
  assert.equal(SHORTCUTS_STYLE_ID, 'keyboard-shortcuts-overlay-styles');
});

test('SHORTCUT_GROUPS has the 5 expected frozen categories in order', () => {
  assert.equal(Object.isFrozen(SHORTCUT_GROUPS), true);
  assert.equal(SHORTCUT_GROUPS.length, 5);
  assert.deepEqual(
    SHORTCUT_GROUPS.map((g) => g.id),
    ['navigation', 'workspace', 'voice', 'gestures', 'gamepad'],
  );
  assert.deepEqual(SHORTCUT_GROUP_ORDER, ['navigation', 'workspace', 'voice', 'gestures', 'gamepad']);
  assert.deepEqual(
    SHORTCUT_GROUPS.map((g) => g.title),
    [
      'Navigation & Search',
      'Spatial Workspace',
      'Voice & NeuTTS',
      '26-Joint Bare-Hand Gestures',
      'Gamepad & Watch Crown',
    ],
  );
  assert.deepEqual(
    SHORTCUT_GROUPS.map((g) => g.shortcuts.length),
    [4, 5, 3, 5, 3],
  );
  assert.equal(ALL_SHORTCUTS.length, 20);
  for (const group of SHORTCUT_GROUPS) {
    assert.equal(Object.isFrozen(group), true, `${group.id} frozen`);
    assert.ok(group.icon);
    for (const shortcut of group.shortcuts) {
      assert.equal(Object.isFrozen(shortcut), true, `${shortcut.id} frozen`);
      assert.ok(Array.isArray(shortcut.keys));
      assert.ok(Array.isArray(shortcut.padInputs));
      assert.equal(Object.isFrozen(shortcut.keys), true);
      assert.equal(Object.isFrozen(shortcut.padInputs), true);
    }
  }
});

test('catalogue labels and combos match the spatial shortcut spec', () => {
  const snapshot = SHORTCUT_GROUPS.map((group) => ({
    title: group.title,
    shortcuts: group.shortcuts.map((s) => ({ combo: s.combo, label: s.label, kind: s.kind })),
  }));

  assert.deepEqual(snapshot, [
    {
      title: 'Navigation & Search',
      shortcuts: [
        { combo: 'Mod+K', label: 'Spatial Command Palette', kind: 'keyboard' },
        { combo: '?', label: 'Toggle Shortcuts Overlay', kind: 'keyboard' },
        { combo: 'Esc', label: 'Close Active Dialog/Drawer', kind: 'keyboard' },
        { combo: '1–5', label: 'Switch 5 Spatial Modes', kind: 'keyboard' },
      ],
    },
    {
      title: 'Spatial Workspace',
      shortcuts: [
        { combo: 'R', label: 'Recenter 6DoF Space', kind: 'keyboard' },
        { combo: '0–5', label: 'Electrochromic Dimming Level', kind: 'keyboard' },
        { combo: 'F', label: 'Focus / Maximize Active Panel', kind: 'keyboard' },
        { combo: 'P', label: 'Pin Panel to 6DoF World Anchor', kind: 'keyboard' },
        { combo: 'M', label: 'Toggle Radial Hand Menu', kind: 'keyboard' },
      ],
    },
    {
      title: 'Voice & NeuTTS',
      shortcuts: [
        { combo: 'V / Space', label: 'Hold/Toggle Voice Orb', kind: 'keyboard' },
        { combo: 'L', label: 'Cycle 9 Interpreter Languages', kind: 'keyboard' },
        { combo: 'B', label: 'Barge-In / Stop Speech', kind: 'keyboard' },
      ],
    },
    {
      title: '26-Joint Bare-Hand Gestures',
      shortcuts: [
        { combo: 'Index-Thumb Pinch', label: 'Select & Drag Panel', kind: 'gesture' },
        { combo: 'Double Pinch', label: 'Maximize / Play-Pause', kind: 'gesture' },
        { combo: 'Open Palm Hold', label: 'Summon Radial OS Dock', kind: 'gesture' },
        { combo: 'Two-Hand Pull', label: 'Resize & Curve Screen', kind: 'gesture' },
        { combo: 'Wrist Flip', label: 'Quick Status & Dimming', kind: 'gesture' },
      ],
    },
    {
      title: 'Gamepad & Watch Crown',
      shortcuts: [
        { combo: 'LB / RB', label: 'Cycle Focus Window', kind: 'gamepad' },
        { combo: 'Guide + D-Pad', label: 'Dimming & Volume', kind: 'gamepad' },
        { combo: 'Watch Crown Twist', label: 'Fine Electrochromic Dimmer', kind: 'gamepad' },
      ],
    },
  ]);
});

test('every shortcut has a unique id, description, and match metadata', () => {
  const ids = new Set();
  for (const group of SHORTCUT_GROUPS) {
    for (const shortcut of group.shortcuts) {
      assert.match(shortcut.id, /^[a-z0-9-]+$/);
      assert.equal(ids.has(shortcut.id), false, `duplicate id ${shortcut.id}`);
      ids.add(shortcut.id);
      assert.ok(shortcut.description.length > 5);
      if (shortcut.kind === 'keyboard') {
        assert.ok(shortcut.keys.length >= 1);
        assert.equal(shortcut.padInputs.length, 0);
        assert.equal(formatKeyCombo(shortcut.combo, { platform: 'mac' }).length > 0, true);
      } else if (shortcut.kind === 'gesture') {
        assert.equal(shortcut.keys.length, 0);
        assert.equal(shortcut.padInputs.length, 0);
      } else {
        assert.equal(shortcut.kind, 'gamepad');
        assert.equal(shortcut.keys.length, 0);
        assert.ok(shortcut.padInputs.length >= 1);
      }
    }
  }
  assert.equal(ids.size, 20);
  assert.equal(SHORTCUT_GROUPS.filter((g) => g.shortcuts.every((s) => s.kind === 'keyboard')).length, 3);
});

test('ALL_SHORTCUTS attaches group metadata and is frozen', () => {
  assert.equal(ALL_SHORTCUTS.length, 20);
  assert.equal(Object.isFrozen(ALL_SHORTCUTS), true);
  const palette = ALL_SHORTCUTS.find((s) => s.id === 'command-palette');
  assert.equal(palette.groupId, 'navigation');
  assert.equal(palette.groupTitle, 'Navigation & Search');
  const crown = ALL_SHORTCUTS.find((s) => s.id === 'watch-crown');
  assert.equal(crown.groupId, 'gamepad');
  assert.equal(crown.groupTitle, 'Gamepad & Watch Crown');
});

test('getShortcutById returns shortcut + group metadata or null', () => {
  const found = getShortcutById('pinch-select');
  assert.equal(found.shortcut.label, 'Select & Drag Panel');
  assert.equal(found.groupId, 'gestures');
  assert.equal(found.groupTitle, '26-Joint Bare-Hand Gestures');
  assert.equal(getShortcutById('missing'), null);
  assert.equal(getShortcutById(null), null);
  assert.equal(getShortcutById(undefined), null);
});

test('PLATFORM_OPTIONS and GAMEPAD_TEST_INPUTS are frozen and labelled', () => {
  assert.equal(Object.isFrozen(PLATFORM_OPTIONS), true);
  assert.deepEqual(
    PLATFORM_OPTIONS.map((p) => p.id),
    ['mac', 'win'],
  );
  assert.deepEqual(
    PLATFORM_OPTIONS.map((p) => p.label),
    ['macOS', 'Windows & Linux'],
  );
  assert.equal(Object.isFrozen(GAMEPAD_TEST_INPUTS), true);
  assert.deepEqual(
    GAMEPAD_TEST_INPUTS.map((g) => g.input),
    ['LB', 'RB', 'Guide+DPad', 'WatchCrown'],
  );
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. filterShortcuts
 * ───────────────────────────────────────────────────────────────────────────── */

const flatten = (groups) => groups.flatMap((g) => g.shortcuts.map((s) => s.id));

test('filterShortcuts with empty/whitespace queries returns all 20 shortcuts as copies', () => {
  for (const query of ['', '   ', null, undefined]) {
    const result = filterShortcuts(SHORTCUT_GROUPS, query);
    assert.equal(result.length, 5);
    assert.equal(flatten(result).length, 20);
    assert.notEqual(result, SHORTCUT_GROUPS);
    assert.notEqual(result[0], SHORTCUT_GROUPS[0]);
    assert.notEqual(result[0].shortcuts, SHORTCUT_GROUPS[0].shortcuts);
  }
  assert.equal(flatten(filterShortcuts(SHORTCUT_GROUPS, '')).length, 20);
});

test('filterShortcuts is case-insensitive and matches labels, combos and descriptions', () => {
  assert.deepEqual(flatten(filterShortcuts(SHORTCUT_GROUPS, 'COMMAND PALETTE')), ['command-palette']);
  assert.deepEqual(flatten(filterShortcuts(SHORTCUT_GROUPS, 'mod+k')), ['command-palette']);
  assert.deepEqual(flatten(filterShortcuts(SHORTCUT_GROUPS, 'esc')), ['close-dialog']);
  assert.deepEqual(flatten(filterShortcuts(SHORTCUT_GROUPS, 'recENTER')), ['recenter-space']);
  assert.deepEqual(flatten(filterShortcuts(SHORTCUT_GROUPS, 'barge-in')), ['barge-in']);
  assert.deepEqual(flatten(filterShortcuts(SHORTCUT_GROUPS, 'pin to 6dof')), ['pin-panel']);
});

test('filterShortcuts matches whole categories by group title', () => {
  const voice = filterShortcuts(SHORTCUT_GROUPS, 'voice');
  assert.equal(voice.length, 1);
  assert.equal(voice[0].id, 'voice');
  assert.deepEqual(
    voice[0].shortcuts.map((s) => s.id),
    ['voice-orb', 'interpreter-lang', 'barge-in'],
  );

  const gamepad = filterShortcuts(SHORTCUT_GROUPS, 'gamepad');
  assert.equal(gamepad.length, 1);
  assert.equal(gamepad[0].shortcuts.length, 3);

  const gestures = filterShortcuts(SHORTCUT_GROUPS, 'bare-hand');
  assert.equal(gestures.length, 1);
  assert.equal(gestures[0].id, 'gestures');
  assert.equal(gestures[0].shortcuts.length, 5);

  const workspace = filterShortcuts(SHORTCUT_GROUPS, 'spatial workspace');
  assert.equal(workspace.length, 1);
  assert.equal(workspace[0].id, 'workspace');
  assert.equal(workspace[0].shortcuts.length, 5);
});

test('filterShortcuts narrows gestures, dimming and crown queries correctly', () => {
  const pinch = filterShortcuts(SHORTCUT_GROUPS, 'pinch');
  assert.equal(pinch.length, 1);
  assert.equal(pinch[0].id, 'gestures');
  assert.deepEqual(
    pinch[0].shortcuts.map((s) => s.id).sort(),
    ['double-pinch', 'pinch-select'],
  );

  const dimming = filterShortcuts(SHORTCUT_GROUPS, 'dimming');
  assert.deepEqual(flatten(dimming).sort(), ['dimming-level', 'guide-dpad', 'wrist-flip']);

  const crownOnly = filterShortcuts(SHORTCUT_GROUPS, 'watch-crown');
  assert.deepEqual(flatten(crownOnly), ['watch-crown']);

  const crownCategory = filterShortcuts(SHORTCUT_GROUPS, 'crown');
  assert.equal(crownCategory.length, 1);
  assert.equal(crownCategory[0].id, 'gamepad');
  assert.equal(crownCategory[0].shortcuts.length, 3);

  const radial = filterShortcuts(SHORTCUT_GROUPS, 'radial menu');
  assert.deepEqual(flatten(radial), ['radial-menu']);
});

test('filterShortcuts returns an empty list for unknown queries and never mutates input', () => {
  assert.deepEqual(filterShortcuts(SHORTCUT_GROUPS, 'zzz-no-match'), []);
  assert.deepEqual(filterShortcuts(SHORTCUT_GROUPS, 'quantum teleport'), []);
  const before = JSON.stringify(SHORTCUT_GROUPS);
  filterShortcuts(SHORTCUT_GROUPS, 'voice');
  filterShortcuts(SHORTCUT_GROUPS, '');
  assert.equal(JSON.stringify(SHORTCUT_GROUPS), before);
  assert.equal(flatten(filterShortcuts(SHORTCUT_GROUPS, '')).length, 20);
});

test('filterShortcuts handles non-array groups gracefully', () => {
  assert.equal(flatten(filterShortcuts(null, '')).length, 20);
  assert.equal(flatten(filterShortcuts(undefined, 'voice')).length, 3);
  assert.deepEqual(filterShortcuts([{ id: 'empty', title: 'Empty', shortcuts: [] }], 'x'), []);
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. formatKeyCombo / platform formatting
 * ───────────────────────────────────────────────────────────────────────────── */

test('normalizePlatform maps aliases to mac or win', () => {
  for (const alias of ['mac', 'macOS', 'darwin', 'OSX', 'Mac']) {
    assert.equal(normalizePlatform(alias), 'mac', alias);
  }
  for (const alias of ['win', 'windows', 'Windows 11', 'linux', 'Linux', 'win32']) {
    assert.equal(normalizePlatform(alias), 'win', alias);
  }
  assert.equal(normalizePlatform(undefined), 'mac');
  assert.equal(normalizePlatform(null), 'mac');
  assert.equal(normalizePlatform('mystery'), 'mac');
});

test('formatKeyCombo adapts Mod to ⌘ on macOS and Ctrl on Windows/Linux', () => {
  assert.equal(formatKeyCombo('Mod+K', { platform: 'mac' }), '⌘+K');
  assert.equal(formatKeyCombo('Mod+K', { platform: 'win' }), 'Ctrl+K');
  assert.equal(formatKeyCombo('Mod+K', { platform: 'windows' }), 'Ctrl+K');
  assert.equal(formatKeyCombo('Mod+K', { platform: 'linux' }), 'Ctrl+K');
  assert.equal(formatKeyCombo('Mod+K'), '⌘+K');
  assert.equal(formatKeyCombo('Mod+Shift+L', { platform: 'mac' }), '⌘+Shift+L');
  assert.equal(formatKeyCombo('Mod+Shift+L', { platform: 'linux' }), 'Ctrl+Shift+L');
  assert.equal(formatKeyCombo('Mod+Alt+P', { platform: 'win' }), 'Ctrl+Alt+P');
});

test('formatKeyCombo passes through non-Mod keys and guards empty/null inputs', () => {
  for (const platform of ['mac', 'win']) {
    assert.equal(formatKeyCombo('?', { platform }), '?');
    assert.equal(formatKeyCombo('Esc', { platform }), 'Esc');
    assert.equal(formatKeyCombo('R', { platform }), 'R');
    assert.equal(formatKeyCombo('Space', { platform }), 'Space');
    assert.equal(formatKeyCombo('V / Space', { platform }), 'V / Space');
    assert.equal(formatKeyCombo('1–5', { platform }), '1–5');
  }
  assert.equal(formatKeyCombo(null), '');
  assert.equal(formatKeyCombo(undefined), '');
  assert.equal(formatKeyCombo(''), '');
  assert.equal(formatKeyCombo(' Mod + K ', { platform: 'win' }), 'Ctrl+K');
  assert.equal(formatKeyCombo('Cmd+Space', { platform: 'mac' }), '⌘+Space');
  assert.equal(formatKeyCombo('Cmd+Space', { platform: 'win' }), 'Ctrl+Space');
});

test('displayShortcutCombo formats keyboard combos and leaves gesture/gamepad text intact', () => {
  const palette = getShortcutById('command-palette').shortcut;
  const voice = getShortcutById('voice-orb').shortcut;
  const palm = getShortcutById('palm-dock').shortcut;
  const guide = getShortcutById('guide-dpad').shortcut;
  assert.equal(displayShortcutCombo(palette, 'mac'), '⌘+K');
  assert.equal(displayShortcutCombo(palette, 'win'), 'Ctrl+K');
  assert.equal(displayShortcutCombo(voice, 'win'), 'V / Space');
  assert.equal(displayShortcutCombo(palm, 'win'), 'Open Palm Hold');
  assert.equal(displayShortcutCombo(guide, 'win'), 'Guide + D-Pad');
  assert.equal(displayShortcutCombo(null, 'mac'), '');
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. normalizeKeyEvent & matching
 * ───────────────────────────────────────────────────────────────────────────── */

test('normalizeKeyEvent matches navigation & search shortcuts', () => {
  const palette = normalizeKeyEvent(key({ key: 'k', code: 'KeyK', metaKey: true }));
  assert.equal(palette.key, 'K');
  assert.equal(palette.code, 'KeyK');
  assert.equal(palette.combo, 'Mod+K');
  assert.equal(palette.matchedShortcut.id, 'command-palette');
  assert.equal(palette.matchedShortcut.groupId, 'navigation');
  assert.deepEqual(palette.matchedShortcutIds, ['command-palette']);

  const paletteCtrl = normalizeKeyEvent(key({ key: 'k', code: 'KeyK', ctrlKey: true }));
  assert.equal(paletteCtrl.combo, 'Mod+K');
  assert.equal(paletteCtrl.matchedShortcut.id, 'command-palette');

  const overlayToggle = normalizeKeyEvent(key({ key: '?', code: 'Slash', shiftKey: true }));
  assert.equal(overlayToggle.key, '?');
  assert.equal(overlayToggle.combo, '?');
  assert.equal(overlayToggle.matchedShortcut.groupId, 'navigation');
  assert.equal(overlayToggle.shiftKey, true);
  assert.equal(overlayToggle.matchedShortcut.id, 'toggle-shortcuts');

  const esc = normalizeKeyEvent(key({ key: 'Escape', code: 'Escape' }));
  assert.equal(esc.key, 'Esc');
  assert.equal(esc.combo, 'Esc');
  assert.equal(esc.matchedShortcut.id, 'close-dialog');
});

test('normalizeKeyEvent maps digits 1–5 and 0 to spatial modes & dimming ranges', () => {
  for (const digit of ['1', '2', '3', '4', '5']) {
    const telemetry = normalizeKeyEvent(key({ key: digit, code: `Digit${digit}` }));
    assert.equal(telemetry.combo, digit);
    assert.equal(telemetry.matchedShortcut.id, 'spatial-modes');
    assert.deepEqual(telemetry.matchedShortcutIds, ['spatial-modes', 'dimming-level']);
  }
  const dim = normalizeKeyEvent(key({ key: '0', code: 'Digit0' }));
  assert.equal(dim.combo, '0');
  assert.equal(dim.matchedShortcut.id, 'dimming-level');
  assert.deepEqual(dim.matchedShortcutIds, ['dimming-level']);
  assert.equal(dim.matchedShortcut.label, 'Electrochromic Dimming Level');
});

test('normalizeKeyEvent matches spatial workspace letter shortcuts', () => {
  const expectations = {
    r: 'recenter-space',
    f: 'focus-panel',
    p: 'pin-panel',
    m: 'radial-menu',
  };
  for (const [letter, id] of Object.entries(expectations)) {
    const telemetry = normalizeKeyEvent(key({ key: letter, code: `Key${letter.toUpperCase()}` }));
    assert.equal(telemetry.key, letter.toUpperCase());
    assert.equal(telemetry.combo, letter.toUpperCase());
    assert.equal(telemetry.matchedShortcut.id, id);
    assert.equal(telemetry.matchedShortcut.groupId, 'workspace');
  }
});

test('normalizeKeyEvent matches voice shortcuts including Space', () => {
  const v = normalizeKeyEvent(key({ key: 'v', code: 'KeyV' }));
  assert.equal(v.matchedShortcut.id, 'voice-orb');
  const space = normalizeKeyEvent(key({ key: ' ', code: 'Space' }));
  assert.equal(space.key, 'Space');
  assert.equal(space.combo, 'Space');
  assert.equal(space.matchedShortcut.id, 'voice-orb');
  const spaceNamed = normalizeKeyEvent(key({ key: 'Space', code: 'Space' }));
  assert.equal(spaceNamed.matchedShortcut.id, 'voice-orb');
  const l = normalizeKeyEvent(key({ key: 'l', code: 'KeyL' }));
  assert.equal(l.matchedShortcut.id, 'interpreter-lang');
  const b = normalizeKeyEvent(key({ key: 'b', code: 'KeyB' }));
  assert.equal(b.matchedShortcut.id, 'barge-in');
});

test('normalizeKeyEvent does not match unmodified letters, extra modifiers, or gestures', () => {
  const bareK = normalizeKeyEvent(key({ key: 'k', code: 'KeyK' }));
  assert.equal(bareK.combo, 'K');
  assert.equal(bareK.matchedShortcut, null);
  assert.deepEqual(bareK.matchedShortcutIds, []);

  const shiftedR = normalizeKeyEvent(key({ key: 'R', code: 'KeyR', shiftKey: true }));
  assert.equal(shiftedR.combo, 'Shift+R');
  assert.equal(shiftedR.matchedShortcut, null);

  const ctrlDigit = normalizeKeyEvent(key({ key: '1', code: 'Digit1', ctrlKey: true }));
  assert.equal(ctrlDigit.combo, 'Mod+1');
  assert.equal(ctrlDigit.matchedShortcut, null);

  const cmdQuestion = normalizeKeyEvent(key({ key: '?', code: 'Slash', metaKey: true, shiftKey: true }));
  assert.equal(cmdQuestion.combo, 'Mod+?');
  assert.equal(cmdQuestion.matchedShortcut, null);

  const arrow = normalizeKeyEvent(key({ key: 'ArrowUp', code: 'ArrowUp' }));
  assert.equal(arrow.combo, 'ArrowUp');
  assert.equal(arrow.matchedShortcut, null);
});

test('normalizeKeyEvent handles modifier-only, empty, null and code-fallback events', () => {
  const shiftOnly = normalizeKeyEvent(key({ key: 'Shift', code: 'ShiftLeft', shiftKey: true }));
  assert.equal(shiftOnly.combo, 'Shift');
  assert.equal(shiftOnly.matchedShortcut, null);

  const ctrlOnly = normalizeKeyEvent(key({ key: 'Control', code: 'ControlLeft', ctrlKey: true }));
  assert.equal(ctrlOnly.key, 'Ctrl');
  assert.equal(ctrlOnly.combo, 'Ctrl');
  assert.equal(ctrlOnly.matchedShortcut, null);

  const metaOnly = normalizeKeyEvent(key({ key: 'Meta', code: 'MetaLeft', metaKey: true }));
  assert.equal(metaOnly.key, 'Cmd');
  assert.equal(metaOnly.combo, 'Cmd');

  assert.deepEqual(normalizeKeyEvent(null), {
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
  });

  const codeFallback = normalizeKeyEvent(key({ code: 'KeyF' }));
  assert.equal(codeFallback.key, 'F');
  assert.equal(codeFallback.matchedShortcut.id, 'focus-panel');

  const spaceFallback = normalizeKeyEvent(key({ code: 'Space' }));
  assert.equal(spaceFallback.matchedShortcut.id, 'voice-orb');
});

test('matchShortcutsByCombo and matchShortcutsByPadInput resolve catalogue entries', () => {
  assert.deepEqual(
    matchShortcutsByCombo('mod+k').map((s) => s.id),
    ['command-palette'],
  );
  assert.deepEqual(
    matchShortcutsByCombo('Space').map((s) => s.id),
    ['voice-orb'],
  );
  assert.deepEqual(matchShortcutsByCombo('not-a-key'), []);
  assert.deepEqual(matchShortcutsByCombo(''), []);

  assert.deepEqual(
    matchShortcutsByPadInput('LB').map((s) => s.id),
    ['bumper-cycle'],
  );
  assert.deepEqual(
    matchShortcutsByPadInput('RB').map((s) => s.id),
    ['bumper-cycle'],
  );
  assert.deepEqual(
    matchShortcutsByPadInput('Guide+DPad').map((s) => s.id),
    ['guide-dpad'],
  );
  assert.deepEqual(
    matchShortcutsByPadInput('WatchCrown').map((s) => s.id),
    ['watch-crown'],
  );
  assert.deepEqual(matchShortcutsByPadInput('Unknown'), []);
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 5. Editable-target guard
 * ───────────────────────────────────────────────────────────────────────────── */

test('isEditableTarget guards inputs, textareas, selects and contenteditable trees', () => {
  const doc = new FakeDocument();
  for (const tag of ['input', 'textarea', 'select']) {
    const el = doc.createElement(tag);
    assert.equal(isEditableTarget(el), true, tag);
  }
  const text = doc.createElement('div');
  text.setAttribute('contenteditable', 'true');
  assert.equal(isEditableTarget(text), true);
  const emptyAttr = doc.createElement('div');
  emptyAttr.setAttribute('contenteditable', '');
  assert.equal(isEditableTarget(emptyAttr), true);
  const plaintext = doc.createElement('div');
  plaintext.setAttribute('contenteditable', 'plaintext-only');
  assert.equal(isEditableTarget(plaintext), true);

  const child = doc.createElement('span');
  text.appendChild(child);
  assert.equal(isEditableTarget(child), true);
  const grandchild = doc.createElement('b');
  child.appendChild(grandchild);
  assert.equal(isEditableTarget(grandchild), true);

  const off = doc.createElement('div');
  off.setAttribute('contenteditable', 'false');
  assert.equal(isEditableTarget(off), false);

  const computed = doc.createElement('div');
  computed.isContentEditable = true;
  assert.equal(isEditableTarget(computed), true);

  const plain = doc.createElement('div');
  assert.equal(isEditableTarget(plain), false);
  assert.equal(isEditableTarget(doc.body), false);
  assert.equal(isEditableTarget(null), false);
  assert.equal(isEditableTarget(undefined), false);
  assert.equal(isEditableTarget({ tagName: 'INPUT' }), true);
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 6. Styles
 * ───────────────────────────────────────────────────────────────────────────── */

test('SHORTCUTS_CSS styles the overlay, keycaps, tester pill and active rows', () => {
  assert.ok(SHORTCUTS_CSS.length > 1500);
  for (const fragment of [
    '.kso-backdrop',
    '.kso-panel',
    '.kso-platform-toggle',
    '.kso-platform-btn.is-active',
    '.kso-filter',
    '.kso-tester-pill',
    '.kso-tester-pill[data-state="matched"]',
    '.kso-gamepad-chip',
    '.kso-keycap',
    '.kso-row.is-active',
    '.kso-row[hidden]',
    '.kso-empty[hidden]',
  ]) {
    assert.ok(SHORTCUTS_CSS.includes(fragment), `CSS includes ${fragment}`);
  }
});

test('ensureShortcutsStyles injects once and tolerates missing documents', () => {
  const doc = new FakeDocument();
  const first = ensureShortcutsStyles(doc);
  assert.ok(first);
  assert.equal(first.id, SHORTCUTS_STYLE_ID);
  assert.equal(first.textContent, SHORTCUTS_CSS);
  assert.equal(doc.head.children.length, 1);
  const second = ensureShortcutsStyles(doc);
  assert.equal(second, first);
  assert.equal(doc.head.children.length, 1);
  assert.equal(ensureShortcutsStyles(null), null);
  assert.equal(ensureShortcutsStyles({}), null);
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 7. mountShortcutsOverlay — lifecycle, keyboard, filter, platform, tester
 * ───────────────────────────────────────────────────────────────────────────── */

test('mountShortcutsOverlay returns null without a DOM document', () => {
  assert.equal(mountShortcutsOverlay({ document: null }), null);
});

test('mountShortcutsOverlay exposes the full controller API and starts closed', () => {
  const { doc, controller, root } = mount();
  for (const method of [
    'open',
    'close',
    'toggle',
    'isOpen',
    'setFilter',
    'setPlatform',
    'getState',
    'destroy',
  ]) {
    assert.equal(typeof controller[method], 'function', method);
  }
  assert.equal(controller.isOpen(), false);
  assert.equal(controller.getState().open, false);
  assert.equal(controller.getState().platform, 'mac');
  assert.equal(controller.getState().filter, '');
  assert.equal(controller.getState().totalShortcuts, 20);
  assert.equal(controller.getState().visibleCount, 20);
  assert.equal(controller.getState().destroyed, false);

  const backdrop = byAttr(root, 'data-kso', 'backdrop')[0];
  assert.ok(backdrop);
  assert.equal(backdrop.hidden, true);
  assert.equal(backdrop.getAttribute('aria-hidden'), 'true');
  assert.equal(doc.body.children.includes(backdrop), true);
  assert.equal(byAttr(root, 'data-shortcut-id', '').length, 0);
  assert.equal(byAttr(root, 'data-shortcut-id', 'command-palette').length, 1);
  assert.equal(rowFor(root, 'command-palette').classList.contains('kso-row'), true);
  assert.equal(rowFor(root, 'command-palette').getAttribute('data-kind'), 'keyboard');
  assert.equal(rowFor(root, 'pinch-select').getAttribute('data-kind'), 'gesture');
  assert.equal(rowFor(root, 'bumper-cycle').getAttribute('data-keys'), '');
});

test('open/close/toggle manage backdrop visibility, ARIA and callbacks', () => {
  const calls = [];
  const { doc, controller, root } = mount({
    onOpen: (state, detail) => calls.push(['open', state.open, detail?.reason]),
    onClose: (state, detail) => calls.push(['close', state.open, detail?.reason]),
  });
  const backdrop = byAttr(root, 'data-kso', 'backdrop')[0];

  assert.equal(controller.open({ reason: 'manual' }), true);
  assert.equal(controller.isOpen(), true);
  assert.equal(controller.getState().open, true);
  assert.equal(backdrop.hidden, false);
  assert.equal(backdrop.getAttribute('aria-hidden'), 'false');
  assert.equal(backdrop.classList.contains('is-open'), true);
  assert.equal(controller.open(), false, 'already open');

  assert.equal(controller.close({ reason: 'manual' }), true);
  assert.equal(controller.isOpen(), false);
  assert.equal(backdrop.hidden, true);
  assert.equal(backdrop.getAttribute('aria-hidden'), 'true');
  assert.equal(backdrop.classList.contains('is-open'), false);
  assert.equal(controller.close(), false, 'already closed');

  assert.equal(controller.toggle(), true);
  assert.equal(controller.toggle(), false);
  assert.equal(controller.isOpen(), false);

  assert.deepEqual(calls, [
    ['open', true, 'manual'],
    ['close', false, 'manual'],
    ['open', true, 'toggle'],
    ['close', false, 'toggle'],
  ]);
});

test('open moves focus into the dialog and closing restores the previously focused control', () => {
  const { doc, controller, root } = mount();
  const trigger = doc.createElement('button');
  trigger.setAttribute('type', 'button');
  doc.body.appendChild(trigger);
  trigger.focus();
  assert.equal(doc.activeElement, trigger);

  const panel = byClass(root, 'kso-panel')[0];
  const filterInput = byAttr(root, 'data-kso', 'filter')[0];

  controller.open();
  assert.equal(doc.activeElement, panel, 'focus enters the dialog panel');
  assert.equal(panel.getAttribute('tabindex'), '-1');

  const esc = doc.dispatchKey({ key: 'Escape', code: 'Escape', target: panel });
  assert.equal(esc.defaultPrevented, true);
  assert.equal(controller.isOpen(), false);
  assert.equal(doc.activeElement, trigger, 'Escape restores focus to the trigger');

  controller.open();
  assert.equal(doc.activeElement, panel);
  filterInput.focus();
  const beforeTyping = controller.getState();
  const question = doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true, target: filterInput });
  assert.equal(controller.isOpen(), true, 'typing ? in the filter does not toggle the overlay');
  assert.equal(question.defaultPrevented, false);
  assert.deepEqual(controller.getState().activeShortcutIds, beforeTyping.activeShortcutIds);
  assert.deepEqual(controller.getState().lastInput, beforeTyping.lastInput);

  const filterEsc = doc.dispatchKey({ key: 'Escape', code: 'Escape', target: filterInput });
  assert.equal(filterEsc.defaultPrevented, true);
  assert.equal(controller.isOpen(), false);
  assert.equal(doc.activeElement, trigger, 'Escape from the filter restores focus to the trigger');

  controller.open();
  assert.equal(doc.activeElement, panel);
  controller.destroy();
  assert.equal(doc.activeElement, trigger, 'destroying an open overlay restores focus');
});

test('mount option initialOpen / open starts the overlay open', () => {
  const a = mount({ initialOpen: true });
  assert.equal(a.controller.isOpen(), true);
  assert.equal(byAttr(a.root, 'data-kso', 'backdrop')[0].hidden, false);
  const b = mount({ open: true });
  assert.equal(b.controller.isOpen(), true);
  const c = mount({ initialOpen: false });
  assert.equal(c.controller.isOpen(), false);
});

test('close button and backdrop click close the overlay, panel clicks do not', () => {
  const { controller, root } = mount();
  const backdrop = byAttr(root, 'data-kso', 'backdrop')[0];
  const panel = byClass(root, 'kso-panel')[0];
  const closeButton = byAttr(root, 'data-kso', 'close')[0];

  controller.open();
  // Simulate a click on the inner panel bubbling to the backdrop: target is the panel.
  backdrop.dispatchEvent({ type: 'click', target: panel, bubbles: false });
  assert.equal(controller.isOpen(), true, 'panel click must not close');

  closeButton.click();
  assert.equal(controller.isOpen(), false, 'close button closes');

  controller.open();
  backdrop.dispatchEvent({ type: 'click', target: backdrop, bubbles: false });
  assert.equal(controller.isOpen(), false, 'backdrop click closes');
});

test('? toggles the overlay open and closed; Esc closes an open overlay', () => {
  const { doc, controller, root } = mount();
  const firstEvt = doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true });
  assert.equal(controller.isOpen(), true);
  assert.equal(firstEvt.defaultPrevented, true);
  assert.equal(controller.getState().lastInput.matchedShortcut.id, 'toggle-shortcuts');
  assert.equal(rowFor(root, 'toggle-shortcuts').classList.contains('is-active'), true);

  const secondEvt = doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true });
  assert.equal(controller.isOpen(), false);
  assert.equal(secondEvt.defaultPrevented, true);

  doc.dispatchKey({ key: 'r', code: 'KeyR' });
  assert.equal(controller.isOpen(), false, 'ordinary keys do not open overlay');
  assert.equal(controller.getState().lastInput.matchedShortcut.id, 'recenter-space');

  controller.open();
  const escEvt = doc.dispatchKey({ key: 'Escape', code: 'Escape' });
  assert.equal(controller.isOpen(), false);
  assert.equal(escEvt.defaultPrevented, true);

  const escClosed = doc.dispatchKey({ key: 'Escape', code: 'Escape' });
  assert.equal(controller.isOpen(), false);
  assert.equal(escClosed.defaultPrevented, false);
});

test('? is ignored inside inputs, textareas, selects and contenteditable surfaces', () => {
  const { doc, controller } = mount();
  const targets = [];

  for (const tag of ['input', 'textarea', 'select']) {
    const el = doc.createElement(tag);
    doc.body.appendChild(el);
    targets.push([tag, el]);
  }
  const editable = doc.createElement('div');
  editable.setAttribute('contenteditable', 'true');
  const nested = doc.createElement('span');
  editable.appendChild(nested);
  doc.body.appendChild(editable);
  targets.push(['contenteditable', editable]);
  targets.push(['contenteditable-child', nested]);

  for (const [label, target] of targets) {
    doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true, target });
    assert.equal(controller.isOpen(), false, `${label} ignored ?`);
    assert.equal(controller.getState().lastInput, null, `${label} left telemetry untouched`);
  }

  // Guard also respects document.activeElement when focus sits in a text field.
  const input = doc.createElement('input');
  doc.body.appendChild(input);
  input.focus();
  doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true, target: doc.body });
  assert.equal(controller.isOpen(), false, 'activeElement input ignored ?');
  input.blur();

  // Sanity: real body events still open after focus is released.
  doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true });
  assert.equal(controller.isOpen(), true);
});

test('keystrokes in editable fields do not alter live tester state while open', () => {
  const { doc, controller, root } = mount();
  controller.open();
  doc.dispatchKey({ key: 'r', code: 'KeyR' });
  assert.equal(controller.getState().lastInput.matchedShortcut.id, 'recenter-space');

  const input = doc.createElement('input');
  doc.body.appendChild(input);
  doc.dispatchKey({ key: 'k', code: 'KeyK', metaKey: true, target: input });
  assert.equal(controller.getState().lastInput.matchedShortcut.id, 'recenter-space');
  assert.deepEqual(controller.getState().activeShortcutIds, ['recenter-space']);
  assert.equal(rowFor(root, 'recenter-space').classList.contains('is-active'), true);
  assert.equal(rowFor(root, 'command-palette').classList.contains('is-active'), false);
});

test('filter input is ignored for shortcut hotkeys but Escape inside it closes the overlay', () => {
  const { doc, controller, root } = mount();
  const filterInput = byAttr(root, 'data-kso', 'filter')[0];
  controller.open();
  // Typing ? into the filter must not toggle the overlay closed.
  doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true, target: filterInput });
  assert.equal(controller.isOpen(), true);
  // Esc from the filter closes the overlay via its dedicated handler.
  doc.dispatchKey({ key: 'Escape', code: 'Escape', target: filterInput });
  assert.equal(controller.isOpen(), false);
  assert.equal(doc.activeElement, doc.body, 'closing blurs the filter field');
  // With focus released, ? can immediately reopen the overlay.
  doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true });
  assert.equal(controller.isOpen(), true);
});

test('setFilter filters rows, groups, counts, status and empty state', () => {
  const { controller, root } = mount();
  const empty = byAttr(root, 'data-kso', 'empty')[0];
  const status = byAttr(root, 'data-kso', 'status')[0];
  const gesturesSection = byAttr(root, 'data-group-id', 'gestures')[0];
  const voiceSection = byAttr(root, 'data-group-id', 'voice')[0];

  assert.equal(controller.getState().visibleCount, 20);
  assert.equal(empty.hidden, true);
  assert.match(status.textContent, /20 shortcuts/);

  controller.setFilter('pinch');
  const pinchState = controller.getState();
  assert.equal(pinchState.filter, 'pinch');
  assert.equal(pinchState.visibleCount, 2);
  assert.deepEqual(pinchState.visibleShortcutIds.slice().sort(), ['double-pinch', 'pinch-select']);
  assert.equal(rowFor(root, 'pinch-select').hidden, false);
  assert.equal(rowFor(root, 'double-pinch').hidden, false);
  assert.equal(rowFor(root, 'command-palette').hidden, true);
  assert.equal(rowFor(root, 'command-palette').classList.contains('is-filtered-out'), true);
  assert.equal(gesturesSection.hidden, false);
  assert.equal(voiceSection.hidden, true);
  assert.equal(byAttr(gesturesSection, 'data-kso', 'group-count')[0].textContent, '2');
  assert.equal(empty.hidden, true);
  assert.equal(status.textContent, 'Showing 2 of 20 shortcuts');

  controller.setFilter('zzzz');
  assert.equal(controller.getState().visibleCount, 0);
  assert.equal(empty.hidden, false);
  assert.equal(status.textContent, 'Showing 0 of 20 shortcuts');
  for (const section of byClass(root, 'kso-group')) {
    assert.equal(section.hidden, true, `${section.getAttribute('data-group-id')} hidden`);
  }

  controller.setFilter('');
  assert.equal(controller.getState().visibleCount, 20);
  assert.equal(empty.hidden, true);
  for (const row of byClass(root, 'kso-row')) assert.equal(row.hidden, false);
  for (const section of byClass(root, 'kso-group')) assert.equal(section.hidden, false);
  assert.match(status.textContent, /20 shortcuts/);
});

test('typing into the filter input updates state via input events', () => {
  const { controller, root } = mount();
  const filterInput = byAttr(root, 'data-kso', 'filter')[0];

  filterInput.value = 'voice';
  filterInput.dispatchEvent({ type: 'input', bubbles: true, target: filterInput });
  assert.equal(controller.getState().filter, 'voice');
  assert.equal(controller.getState().visibleCount, 3);
  assert.deepEqual(
    controller.getState().visibleShortcutIds.slice().sort(),
    ['barge-in', 'interpreter-lang', 'voice-orb'],
  );
  assert.equal(byAttr(root, 'data-group-id', 'voice')[0].hidden, false);
  assert.equal(byAttr(root, 'data-group-id', 'navigation')[0].hidden, true);

  filterInput.value = '';
  filterInput.dispatchEvent({ type: 'input', bubbles: true, target: filterInput });
  assert.equal(controller.getState().visibleCount, 20);

  // Programmatic setFilter keeps the input value in sync.
  controller.setFilter('gamepad');
  assert.equal(filterInput.value, 'gamepad');
  assert.equal(controller.getState().visibleCount, 3);
  controller.setFilter(null);
  assert.equal(filterInput.value, '');
  assert.equal(controller.getState().filter, '');
});

test('setPlatform adapts keycaps, toggle button state and tester combo text', () => {
  const { doc, controller, root } = mount();
  const macBtn = byAttr(root, 'data-platform', 'mac')[0];
  const winBtn = byAttr(root, 'data-platform', 'win')[0];

  assert.equal(keycapFor(root, 'command-palette').textContent, '⌘+K');
  assert.equal(macBtn.classList.contains('is-active'), true);
  assert.equal(macBtn.getAttribute('aria-pressed'), 'true');
  assert.equal(winBtn.getAttribute('aria-pressed'), 'false');

  assert.equal(controller.setPlatform('win'), 'win');
  assert.equal(controller.getState().platform, 'win');
  assert.equal(keycapFor(root, 'command-palette').textContent, 'Ctrl+K');
  assert.equal(macBtn.classList.contains('is-active'), false);
  assert.equal(winBtn.classList.contains('is-active'), true);
  assert.equal(winBtn.getAttribute('aria-pressed'), 'true');
  assert.equal(keycapFor(root, 'voice-orb').textContent, 'V / Space');
  assert.equal(keycapFor(root, 'pinch-select').textContent, 'Index-Thumb Pinch');
  assert.equal(keycapFor(root, 'guide-dpad').textContent, 'Guide + D-Pad');

  // Clicking platform buttons switches the keycaps.
  macBtn.click();
  assert.equal(controller.getState().platform, 'mac');
  assert.equal(keycapFor(root, 'command-palette').textContent, '⌘+K');
  winBtn.click();
  assert.equal(controller.getState().platform, 'win');
  assert.equal(keycapFor(root, 'command-palette').textContent, 'Ctrl+K');

  // normalizePlatform aliases work through setPlatform.
  assert.equal(controller.setPlatform('linux'), 'win');
  assert.equal(controller.setPlatform('macOS'), 'mac');
  assert.equal(controller.setPlatform(undefined), 'mac');

  // Tester pill combo re-formats when the platform changes.
  controller.open();
  doc.dispatchKey({ key: 'k', code: 'KeyK', metaKey: true });
  const testerCombo = () => byClass(byAttr(root, 'data-kso', 'tester')[0], 'kso-tester-combo')[0];
  assert.equal(testerCombo().textContent, '⌘+K');
  controller.setPlatform('win');
  assert.equal(testerCombo().textContent, 'Ctrl+K');
  controller.setPlatform('mac');
  assert.equal(testerCombo().textContent, '⌘+K');
  controller.close();
});

test('live Key & Gamepad Press Tester pill shows telemetry and lights matching rows', () => {
  const inputs = [];
  const { doc, controller, root } = mount({ onInput: (event) => inputs.push(event) });
  const tester = byAttr(root, 'data-kso', 'tester')[0];
  const testerLabel = byClass(tester, 'kso-tester-label')[0];
  const testerCombo = byClass(tester, 'kso-tester-combo')[0];
  const testerMatch = byClass(tester, 'kso-tester-match')[0];
  const recenterRow = rowFor(root, 'recenter-space');
  const paletteRow = rowFor(root, 'command-palette');

  assert.equal(tester.getAttribute('data-state'), 'idle');
  assert.equal(tester.classList.contains('is-matched'), false);

  controller.open();

  // Press R → row lights up, pill shows key + code + matched label.
  doc.dispatchKey({ key: 'r', code: 'KeyR' });
  assert.equal(controller.getState().lastInput.key, 'R');
  assert.equal(controller.getState().lastInput.combo, 'R');
  assert.deepEqual(controller.getState().activeShortcutIds, ['recenter-space']);
  assert.equal(recenterRow.classList.contains('is-active'), true);
  assert.equal(recenterRow.getAttribute('data-active'), 'true');
  assert.equal(tester.getAttribute('data-state'), 'matched');
  assert.equal(tester.classList.contains('is-matched'), true);
  assert.match(testerLabel.textContent, /Key R/);
  assert.match(testerLabel.textContent, /KeyR/);
  assert.equal(testerCombo.textContent, 'R');
  assert.match(testerMatch.textContent, /Recenter 6DoF Space/);
  assert.equal(inputs.length, 1);
  assert.equal(inputs[0].type, 'key');
  assert.deepEqual(inputs[0].matchedShortcutIds, ['recenter-space']);

  // Press X → no match, previous highlight clears, pill shows unmatched.
  doc.dispatchKey({ key: 'x', code: 'KeyX' });
  assert.equal(recenterRow.classList.contains('is-active'), false);
  assert.deepEqual(controller.getState().activeShortcutIds, []);
  assert.equal(tester.getAttribute('data-state'), 'unmatched');
  assert.equal(tester.classList.contains('is-matched'), false);
  assert.equal(testerCombo.textContent, 'X');
  assert.equal(testerMatch.textContent, 'No shortcut bound');

  // Press Mod+K → command palette row lights and pill combo is platform-formatted.
  doc.dispatchKey({ key: 'k', code: 'KeyK', metaKey: true });
  assert.equal(paletteRow.classList.contains('is-active'), true);
  assert.equal(tester.getAttribute('data-state'), 'matched');
  assert.equal(testerCombo.textContent, '⌘+K');
  assert.match(testerMatch.textContent, /Spatial Command Palette/);

  // Ctrl+K matches the same canonical shortcut.
  doc.dispatchKey({ key: 'k', code: 'KeyK', ctrlKey: true });
  assert.equal(paletteRow.classList.contains('is-active'), true);
  assert.deepEqual(controller.getState().activeShortcutIds, ['command-palette']);

  // Digits 1–5 light BOTH overlapping range rows.
  doc.dispatchKey({ key: '2', code: 'Digit2' });
  assert.deepEqual(controller.getState().activeShortcutIds, ['spatial-modes', 'dimming-level']);
  assert.equal(rowFor(root, 'spatial-modes').classList.contains('is-active'), true);
  assert.equal(rowFor(root, 'dimming-level').classList.contains('is-active'), true);
  assert.equal(paletteRow.classList.contains('is-active'), false);
  assert.match(testerMatch.textContent, /Switch 5 Spatial Modes/);

  // Space toggles voice orb match.
  doc.dispatchKey({ key: ' ', code: 'Space' });
  assert.deepEqual(controller.getState().activeShortcutIds, ['voice-orb']);
  assert.equal(rowFor(root, 'voice-orb').classList.contains('is-active'), true);
  assert.equal(testerCombo.textContent, 'Space');

  // Escape still closes the overlay and clears highlights.
  doc.dispatchKey({ key: 'Escape', code: 'Escape' });
  assert.equal(controller.isOpen(), false);
  assert.equal(controller.getState().activeShortcutIds.length, 0);
  assert.equal(rowFor(root, 'voice-orb').classList.contains('is-active'), false);
});

test('gamepad & watch crown chips simulate inputs and light gamepad rows', () => {
  const { controller, root } = mount();
  const tester = byAttr(root, 'data-kso', 'tester')[0];
  const testerLabel = byClass(tester, 'kso-tester-label')[0];
  const testerCombo = byClass(tester, 'kso-tester-combo')[0];
  const testerMatch = byClass(tester, 'kso-tester-match')[0];

  const chips = byClass(root, 'kso-gamepad-chip');
  assert.equal(chips.length, 4);
  const chipFor = (input) => byAttr(root, 'data-gamepad-input', input)[0];

  controller.open();

  chipFor('LB').click();
  assert.equal(controller.getState().lastGamepadInput, 'LB');
  assert.equal(controller.getState().lastInput, null);
  assert.deepEqual(controller.getState().activeShortcutIds, ['bumper-cycle']);
  assert.equal(rowFor(root, 'bumper-cycle').classList.contains('is-active'), true);
  assert.equal(tester.getAttribute('data-state'), 'gamepad');
  assert.match(testerLabel.textContent, /LB/);
  assert.equal(testerCombo.textContent, 'LB');
  assert.match(testerMatch.textContent, /Cycle Focus Window/);

  chipFor('RB').click();
  assert.deepEqual(controller.getState().activeShortcutIds, ['bumper-cycle']);

  chipFor('Guide+DPad').click();
  assert.deepEqual(controller.getState().activeShortcutIds, ['guide-dpad']);
  assert.equal(rowFor(root, 'bumper-cycle').classList.contains('is-active'), false);
  assert.equal(rowFor(root, 'guide-dpad').classList.contains('is-active'), true);
  assert.match(testerMatch.textContent, /Dimming & Volume/);

  chipFor('WatchCrown').click();
  assert.deepEqual(controller.getState().activeShortcutIds, ['watch-crown']);
  assert.equal(rowFor(root, 'watch-crown').classList.contains('is-active'), true);
  assert.match(testerMatch.textContent, /Fine Electrochromic Dimmer/);

  // A physical key press replaces the gamepad highlight.
  const doc = root.ownerDocument;
  doc.dispatchKey({ key: 'm', code: 'KeyM' });
  assert.equal(controller.getState().lastGamepadInput, null);
  assert.deepEqual(controller.getState().activeShortcutIds, ['radial-menu']);
  assert.equal(tester.getAttribute('data-state'), 'matched');
  assert.equal(rowFor(root, 'watch-crown').classList.contains('is-active'), false);
});

test('platform toggle buttons use click events and remain idempotent', () => {
  const { controller, root } = mount({ platform: 'win' });
  assert.equal(controller.getState().platform, 'win');
  assert.equal(keycapFor(root, 'command-palette').textContent, 'Ctrl+K');
  const macBtn = byAttr(root, 'data-platform', 'mac')[0];
  macBtn.click();
  macBtn.click();
  assert.equal(controller.getState().platform, 'mac');
  assert.equal(keycapFor(root, 'command-palette').textContent, '⌘+K');
});

test('custom shortcut groups can be mounted and matched', () => {
  const doc = new FakeDocument();
  const customGroups = [
    {
      id: 'custom',
      title: 'Custom Lab',
      icon: '★',
      asset: '#fff',
      shortcuts: [
        {
          id: 'custom-run',
          combo: 'Mod+Q',
          keys: ['Mod+Q'],
          padInputs: [],
          kind: 'keyboard',
          label: 'Run Spatial Script',
          description: 'Execute the focused automation script',
        },
      ],
    },
  ];
  const controller = mountShortcutsOverlay({ document: doc, groups: customGroups });
  assert.equal(controller.getState().totalShortcuts, 1);
  assert.equal(rowFor(doc.documentElement, 'custom-run') !== null, true);
  doc.dispatchKey({ key: 'q', code: 'KeyQ', metaKey: true });
  assert.deepEqual(controller.getState().activeShortcutIds, ['custom-run']);
  controller.setFilter('run script');
  assert.equal(controller.getState().visibleCount, 1);
  controller.destroy();
});

test('destroy removes listeners, DOM and injected style, and makes controller inert', () => {
  const { doc, controller, root } = mount();
  const backdrop = byAttr(root, 'data-kso', 'backdrop')[0];
  const style = doc.getElementById(SHORTCUTS_STYLE_ID);
  assert.ok(style);
  assert.equal(doc.listenerCount('keydown'), 1);

  controller.open();
  assert.equal(controller.isOpen(), true);

  controller.destroy();
  assert.equal(controller.isOpen(), false);
  assert.equal(controller.getState().open, false);
  assert.equal(controller.getState().destroyed, true);
  assert.equal(doc.body.children.includes(backdrop), false);
  assert.equal(backdrop.parentNode, null);
  assert.equal(doc.head.children.includes(style), false);
  assert.equal(doc.listenerCount('keydown'), 0);

  // Inert after destroy.
  assert.equal(controller.open(), false);
  assert.equal(controller.close(), false);
  assert.equal(controller.toggle(), false);
  assert.equal(controller.isOpen(), false);
  assert.equal(controller.setFilter('x'), controller.getState().filter);
  assert.equal(controller.getState().open, false);
  doc.dispatchKey({ key: '?', code: 'Slash', shiftKey: true });
  assert.equal(controller.isOpen(), false);

  // Double destroy and post-destroy destroy are safe.
  controller.destroy();
  controller.destroy();
});

test('mounting does not duplicate styles and destroy leaves a pre-existing stylesheet', () => {
  const doc = new FakeDocument();
  const preexisting = ensureShortcutsStyles(doc);
  assert.equal(doc.head.children.length, 1);

  const controller = mountShortcutsOverlay({ document: doc });
  assert.equal(doc.head.children.length, 1);
  controller.destroy();
  assert.equal(doc.head.children.includes(preexisting), true, 'pre-existing style retained');

  const second = mountShortcutsOverlay({ document: doc });
  assert.equal(doc.head.children.length, 1);
  second.destroy();
  assert.equal(doc.head.children.includes(preexisting), true);
});

test('mount respects an explicit container option', () => {
  const doc = new FakeDocument();
  const host = doc.createElement('div');
  doc.body.appendChild(host);
  const controller = mountShortcutsOverlay({ document: doc, container: host });
  const backdrop = byAttr(doc.documentElement, 'data-kso', 'backdrop')[0];
  assert.equal(host.children.includes(backdrop), true);
  assert.equal(doc.body.children.includes(backdrop), false);
  controller.destroy();
  assert.equal(host.children.length, 0);
});
