// Blood Aura — Wave 14 Spatial Mind-Map + Wikilink Markdown Notes Vault tests.
// Covers: module syntax/headless hygiene, frozen preset graphs with Markdown
// notes and wikilinks, force layout finiteness/separation/determinism, radial
// layout geometry, wikilink extraction, checklist toggling, Mermaid export
// escaping, and mock-DOM mount/interaction/destroy lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  MINDMAP_PRESETS,
  MINDMAP_PRESET_IDS,
  MINDMAP_PRESET_LIST,
  DEFAULT_MINDMAP_PRESET_ID,
  getMindmapPreset,
  stepForceLayout,
  applyRadialLayout,
  exportMindMapMermaid,
  extractWikilinks,
  toggleChecklistLine,
  escapeMermaidLabel,
  MINDMAP_NOTES_LAB_STYLE_ID,
  MINDMAP_NOTES_LAB_CSS,
  ensureMindMapNotesLabStyles,
  mountMindMapNotesLab,
} from '../site/js/mindmap-notes-lab.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/mindmap-notes-lab.js');
const TEST_PATH = join(ROOT, 'tests/mindmap-notes-lab.test.mjs');
const jsSource = readFileSync(JS_PATH, 'utf8');

/* ── Mock DOM helpers ───────────────────────────────────────────────────── */

function createMockDocument() {
  const head = {
    children: [],
    appendChild(el) {
      head.children.push(el);
      return el;
    },
  };
  const doc = {
    head,
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        style: {},
      };
    },
    getElementById(id) {
      return head.children.find((el) => el.id === id) || null;
    },
    querySelector() {
      return null;
    },
  };
  return doc;
}

function createMockContainer(doc) {
  const listeners = new Map();
  const classes = new Set();
  const container = {
    innerHTML: '',
    ownerDocument: doc || null,
    _input: null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) {
        fn({ preventDefault() {}, target: container, ...event });
      }
    },
    listenerCount(type) {
      return (listeners.get(type) || []).length;
    },
    querySelector(selector) {
      if (selector === '[data-mmn-new-label]') return container._input;
      return null;
    },
    classList: {
      add(name) {
        classes.add(name);
      },
      remove(name) {
        classes.delete(name);
      },
      contains(name) {
        return classes.has(name);
      },
    },
  };
  return container;
}

function makeTarget(attrs = {}, extra = {}) {
  const api = {
    tagName: extra.tagName || 'DIV',
    value: extra.value,
    getAttribute(name) {
      return Object.prototype.hasOwnProperty.call(attrs, name) ? String(attrs[name]) : null;
    },
    closest(selector) {
      const match = /^\[([^\]]+)\]$/.exec(selector);
      if (!match) return null;
      const name = match[1];
      if (!Object.prototype.hasOwnProperty.call(attrs, name)) return null;
      return api;
    },
  };
  return api;
}

function firstChecklistLineIndex(markdown) {
  const lines = String(markdown).split('\n');
  return lines.findIndex((line) => /^\s*[-*+]\s+\[[ xX]\]/.test(line));
}

/* ═══════════════════════════════════════════════════════════════════════════
   1. File hygiene & exports
   ═══════════════════════════════════════════════════════════════════════════ */

test('both owned files exist and are substantive', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/mindmap-notes-lab.js exists');
  assert.ok(existsSync(TEST_PATH), 'tests/mindmap-notes-lab.test.mjs exists');
  assert.ok(statSync(JS_PATH).size > 25000, 'module carries presets, engines, CSS and mounting logic');
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(MINDMAP_NOTES_LAB_CSS, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
});

test('mindmap-notes-lab.js passes node --check syntax validation', () => {
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout);
});

test('module imports in Node without a DOM and never touches document at top level', () => {
  const probe = spawnSync(
    process.execPath,
    [
      '--input-type=module',
      '-e',
      `import(${JSON.stringify(`file://${JS_PATH}`)}).then((m) => { if (m.MINDMAP_PRESET_IDS.length !== 3) process.exit(2); if (typeof m.mountMindMapNotesLab !== 'function') process.exit(3); });`,
    ],
    { encoding: 'utf8' },
  );
  assert.equal(probe.status, 0, probe.stderr || probe.stdout);
});

/* ═══════════════════════════════════════════════════════════════════════════
   2. Frozen presets
   ═══════════════════════════════════════════════════════════════════════════ */

test('MINDMAP_PRESETS exposes the three required graphs, deeply frozen', () => {
  assert.equal(Object.isFrozen(MINDMAP_PRESETS), true);
  assert.deepEqual([...MINDMAP_PRESET_IDS], [
    'aura-os-architecture',
    'product-launch-sprint',
    'trip-to-tokyo',
  ]);
  assert.equal(MINDMAP_PRESET_LIST.length, 3);
  assert.equal(MINDMAP_PRESETS[DEFAULT_MINDMAP_PRESET_ID], MINDMAP_PRESET_LIST[0]);

  const titles = MINDMAP_PRESET_LIST.map((preset) => preset.title);
  assert.deepEqual(titles, [
    'XREAL Aura OS Architecture',
    'Product Launch Sprint',
    'Trip to Tokyo',
  ]);

  assert.equal(getMindmapPreset('trip-to-tokyo'), MINDMAP_PRESETS['trip-to-tokyo']);
  assert.equal(getMindmapPreset({ id: 'product-launch-sprint' }), MINDMAP_PRESETS['product-launch-sprint']);
  assert.equal(getMindmapPreset('missing'), null);

  for (const preset of MINDMAP_PRESET_LIST) {
    assert.equal(Object.isFrozen(preset), true);
    assert.equal(Object.isFrozen(preset.nodes), true);
    assert.equal(Object.isFrozen(preset.edges), true);
    assert.ok(preset.nodes.length >= 10, `${preset.id} has a rich graph`);
    assert.ok(preset.edges.length >= preset.nodes.length - 1, `${preset.id} is connected`);

    const ids = preset.nodes.map((node) => node.id);
    assert.equal(new Set(ids).size, ids.length, `${preset.id} node ids are unique`);
    const idSet = new Set(ids);
    for (const edge of preset.edges) {
      assert.ok(idSet.has(edge.from), `${preset.id} edge from ${edge.from} exists`);
      assert.ok(idSet.has(edge.to), `${preset.id} edge to ${edge.to} exists`);
      assert.notEqual(edge.from, edge.to, 'no self edges');
    }

    let hasChecklist = false;
    let hasWikilink = false;
    for (const node of preset.nodes) {
      assert.equal(Object.isFrozen(node), true);
      assert.ok(typeof node.label === 'string' && node.label.length > 0);
      assert.ok(typeof node.note === 'string' && node.note.length > 20, `${node.id} has a Markdown note`);
      if (/^\s*[-*+]\s+\[[ xX]\]/m.test(node.note)) hasChecklist = true;
      if (extractWikilinks(node.note).length > 0) hasWikilink = true;
    }
    assert.ok(hasChecklist, `${preset.id} includes checkbox Markdown`);
    assert.ok(hasWikilink, `${preset.id} includes [[wikilinks]]`);
  }
});

test('preset wikilinks mostly resolve to real node labels or ids', () => {
  for (const preset of MINDMAP_PRESET_LIST) {
    const names = new Set();
    for (const node of preset.nodes) {
      names.add(node.id.toLowerCase());
      names.add(node.label.toLowerCase());
    }
    const links = [];
    for (const node of preset.nodes) links.push(...extractWikilinks(node.note));
    assert.ok(links.length > 0);
    const resolved = links.filter((link) => names.has(link.toLowerCase()));
    assert.ok(
      resolved.length / links.length >= 0.9,
      `${preset.id}: ${resolved.length}/${links.length} wikilinks resolve`,
    );
  }
});

/* ═══════════════════════════════════════════════════════════════════════════
   3. Force layout
   ═══════════════════════════════════════════════════════════════════════════ */

test('stepForceLayout produces finite, separated, deterministic coordinates without mutating input', () => {
  const nodes = [
    { id: 'a', label: 'A' },
    { id: 'b', label: 'B' },
    { id: 'c', label: 'C' },
    { id: 'd', label: 'D' },
    { id: 'e', label: 'E' },
    { id: 'f', label: 'F' },
  ];
  const edges = [
    { from: 'a', to: 'b' },
    { from: 'a', to: 'c' },
    { from: 'c', to: 'd' },
    { from: 'c', to: 'e' },
  ];
  const snapshot = JSON.parse(JSON.stringify(nodes));

  const first = stepForceLayout(nodes, edges, 120);
  const second = stepForceLayout(nodes, edges, 120);

  assert.deepEqual(nodes, snapshot, 'input nodes are not mutated');
  assert.equal(first.length, nodes.length);
  assert.notEqual(first[0], nodes[0], 'returns fresh node objects');

  for (const node of first) {
    assert.ok(Number.isFinite(node.x) && Number.isFinite(node.y), `${node.id} coordinates finite`);
    assert.ok(Number.isFinite(node.depth === undefined ? 0 : node.depth));
  }

  for (let i = 0; i < first.length; i += 1) {
    for (let j = i + 1; j < first.length; j += 1) {
      const dist = Math.hypot(first[i].x - first[j].x, first[i].y - first[j].y);
      assert.ok(dist >= 33.5, `nodes ${first[i].id}/${first[j].id} separated (${dist.toFixed(2)})`);
    }
  }

  for (let i = 0; i < first.length; i += 1) {
    assert.ok(Math.abs(first[i].x - second[i].x) < 1e-9);
    assert.ok(Math.abs(first[i].y - second[i].y) < 1e-9);
  }
});

test('stepForceLayout handles degenerate input, NaN coords and zero iterations', () => {
  assert.deepEqual(stepForceLayout([], []), []);
  assert.deepEqual(stepForceLayout(null, null), []);

  const single = stepForceLayout([{ id: 'solo', label: 'Solo' }], []);
  assert.equal(single.length, 1);
  assert.equal(single[0].x, 0);
  assert.equal(single[0].y, 0);

  const overlapping = stepForceLayout(
    [
      { id: 'a', x: 0, y: 0 },
      { id: 'b', x: 0, y: 0 },
      { id: 'c', x: Number.NaN, y: 12 },
    ],
    [{ from: 'a', to: 'b' }],
    0,
  );
  assert.equal(overlapping.length, 3);
  for (const node of overlapping) {
    assert.ok(Number.isFinite(node.x) && Number.isFinite(node.y));
  }
  assert.notEqual(overlapping[0].x, overlapping[1].x);
  assert.ok(
    Math.hypot(overlapping[0].x - overlapping[1].x, overlapping[0].y - overlapping[1].y) >= 33.5,
  );
});

/* ═══════════════════════════════════════════════════════════════════════════
   4. Radial layout
   ═══════════════════════════════════════════════════════════════════════════ */

test('applyRadialLayout places root at origin and children on depth rings', () => {
  const nodes = [
    { id: 'root', label: 'Root' },
    { id: 'a', label: 'A' },
    { id: 'b', label: 'B' },
    { id: 'c', label: 'C' },
    { id: 'd', label: 'D' },
  ];
  const edges = [
    { from: 'root', to: 'a' },
    { from: 'root', to: 'b' },
    { from: 'a', to: 'c' },
    { from: 'b', to: 'd' },
  ];
  const result = applyRadialLayout(nodes, edges);
  const byId = new Map(result.map((node) => [node.id, node]));

  assert.equal(byId.get('root').x, 0);
  assert.equal(byId.get('root').y, 0);
  assert.equal(byId.get('root').depth, 0);
  for (const id of ['a', 'b']) {
    const node = byId.get(id);
    assert.equal(node.depth, 1);
    assert.ok(Math.abs(Math.hypot(node.x, node.y) - 150) < 1e-6, `${id} on ring 1`);
  }
  for (const id of ['c', 'd']) {
    const node = byId.get(id);
    assert.equal(node.depth, 2);
    assert.ok(Math.abs(Math.hypot(node.x, node.y) - 300) < 1e-6, `${id} on ring 2`);
  }

  const positions = new Set(result.map((node) => `${node.x.toFixed(3)}:${node.y.toFixed(3)}`));
  assert.equal(positions.size, result.length, 'no overlapping positions');
  assert.equal(nodes[0].x, undefined, 'input not mutated');
});

test('applyRadialLayout handles empty input, cycles and multiple roots', () => {
  assert.deepEqual(applyRadialLayout([], []), []);

  const cyclic = applyRadialLayout(
    [
      { id: 'a' },
      { id: 'b' },
      { id: 'c' },
    ],
    [
      { from: 'a', to: 'b' },
      { from: 'b', to: 'c' },
      { from: 'c', to: 'a' },
    ],
  );
  assert.equal(cyclic.length, 3);
  for (const node of cyclic) {
    assert.ok(Number.isFinite(node.x) && Number.isFinite(node.y));
    assert.ok(Number.isInteger(node.depth));
  }

  const forest = applyRadialLayout(
    [
      { id: 'r1' },
      { id: 'r2' },
      { id: 'c1' },
    ],
    [
      { from: 'r1', to: 'c1' },
    ],
  );
  for (const node of forest) {
    assert.ok(Number.isFinite(node.x) && Number.isFinite(node.y));
  }
  const distinct = new Set(forest.map((node) => `${node.x.toFixed(3)}:${node.y.toFixed(3)}`));
  assert.equal(distinct.size, 3);
});

/* ═══════════════════════════════════════════════════════════════════════════
   5. Wikilinks & checklists
   ═══════════════════════════════════════════════════════════════════════════ */

test('extractWikilinks handles aliases, headings and deduplication', () => {
  assert.deepEqual(extractWikilinks(''), []);
  assert.deepEqual(extractWikilinks('no links here'), []);
  assert.deepEqual(extractWikilinks(null), []);

  const md = `See [[Optics & X1S Pipeline]] and [[Spatial Window Manager|the WM]].
Also [[Optics & X1S Pipeline#Dimmer]] plus [[NeuTTS Voice Engine|voice]] and [[]] and [[   ]].
Refs: [[ankit]] and [[Ankit]].`;
  assert.deepEqual(extractWikilinks(md), [
    'Optics & X1S Pipeline',
    'Spatial Window Manager',
    'NeuTTS Voice Engine',
    'ankit',
  ]);
});

test('toggleChecklistLine toggles only checklist lines and preserves layout', () => {
  const md = [
    '# Note',
    '- [ ] first task',
    '  * [x] nested done',
    '- plain bullet',
    '1. [X] ordered done',
    'not a checklist [ ]',
  ].join('\n');

  const toggledFirst = toggleChecklistLine(md, 1);
  assert.equal(toggledFirst.split('\n')[1], '- [x] first task');
  assert.equal(toggledFirst.split('\n')[0], '# Note');

  const toggledNested = toggleChecklistLine(md, 2);
  assert.equal(toggledNested.split('\n')[2], '  * [ ] nested done');

  const toggledOrdered = toggleChecklistLine(md, 4);
  assert.equal(toggledOrdered.split('\n')[4], '1. [ ] ordered done');

  assert.equal(toggleChecklistLine(md, 3), md, 'plain bullet unchanged');
  assert.equal(toggleChecklistLine(md, 5), md, 'prose unchanged');
  assert.equal(toggleChecklistLine(md, 99), md, 'out of range unchanged');
  assert.equal(toggleChecklistLine(md, -1), md, 'negative index unchanged');
  assert.equal(toggleChecklistLine(null, 0), '');

  const roundTrip = toggleChecklistLine(toggledFirst, 1);
  assert.equal(roundTrip, md, 'toggling twice restores original');
});

/* ═══════════════════════════════════════════════════════════════════════════
   6. Mermaid export
   ═══════════════════════════════════════════════════════════════════════════ */

test('escapeMermaidLabel collapses newlines and escapes syntax characters', () => {
  const escaped = escapeMermaidLabel('  Hello (world)\n[step] "quoted" <script> & \'x\' | `y` \\  ');
  assert.ok(!escaped.includes('\n'), 'newlines collapsed');
  assert.ok(!escaped.includes('(') && !escaped.includes(')'));
  assert.ok(!escaped.includes('[') && !escaped.includes(']'));
  assert.ok(!escaped.includes('<script>'));
  assert.ok(!escaped.includes('"'));
  assert.ok(escaped.includes('&#40;world&#41;'));
  assert.ok(escaped.includes('&lt;script&gt;'));
  assert.ok(escaped.includes('&amp;'));
  assert.ok(escaped.includes('&quot;quoted&quot;'));
  assert.ok(!escaped.includes('\\'));
});

test('exportMindMapMermaid emits mindmap for trees and escapes labels', () => {
  const nodes = [
    { id: 'root', label: 'Root (main) <b>' },
    { id: 'a', label: 'Child "A"' },
    { id: 'b', label: 'Child [B]\nSecond line' },
  ];
  const edges = [
    { from: 'root', to: 'a' },
    { from: 'root', to: 'b' },
  ];
  const out = exportMindMapMermaid(nodes, edges);
  const lines = out.split('\n');
  assert.equal(lines[0], 'mindmap');
  assert.equal(lines.length, 4);
  assert.equal(lines[1].trim(), 'Root &#40;main&#41; &lt;b&gt;');
  assert.equal(lines[2], '    Child &quot;A&quot;');
  assert.equal(lines[3], '    Child &#91;B&#93; Second line');
  assert.ok(!out.includes('<b>'));
  assert.ok(!out.includes('\n\n'));

  const empty = exportMindMapMermaid([], []);
  assert.ok(empty.startsWith('mindmap'));
});

test('exportMindMapMermaid falls back to escaped flowchart for non-tree graphs', () => {
  const nodes = [
    { id: 'a', label: 'Alpha "quoted"' },
    { id: 'b', label: 'Beta' },
    { id: 'c', label: 'Gamma <tag>' },
  ];
  const edges = [
    { from: 'a', to: 'c', label: 'left | right' },
    { from: 'b', to: 'c', label: 'second (edge)' },
  ];
  const out = exportMindMapMermaid(nodes, edges);
  assert.ok(out.startsWith('flowchart TD'));
  assert.ok(out.includes('n0["Alpha &quot;quoted&quot;"]'));
  assert.ok(out.includes('n2["Gamma &lt;tag&gt;"]'));
  assert.ok(out.includes('n0 --&gt;|') === false, 'arrow itself is not escaped');
  assert.ok(out.includes('-->|"left &#124; right"| n2'));
  assert.ok(out.includes('-->|"second &#40;edge&#41;"| n2'));
});

/* ═══════════════════════════════════════════════════════════════════════════
   7. Styles injector
   ═══════════════════════════════════════════════════════════════════════════ */

test('ensureMindMapNotesLabStyles injects the scoped stylesheet once', () => {
  assert.equal(ensureMindMapNotesLabStyles(null), null);
  const doc = createMockDocument();
  const first = ensureMindMapNotesLabStyles(doc);
  assert.equal(first.id, MINDMAP_NOTES_LAB_STYLE_ID);
  assert.equal(first.textContent, MINDMAP_NOTES_LAB_CSS);
  assert.equal(doc.head.children.length, 1);

  const second = ensureMindMapNotesLabStyles(doc);
  assert.equal(second, first);
  assert.equal(doc.head.children.length, 1);
  assert.ok(MINDMAP_NOTES_LAB_CSS.includes('.mmn-svg'));
  assert.ok(MINDMAP_NOTES_LAB_CSS.includes('.mmn-wikilink'));
});

/* ═══════════════════════════════════════════════════════════════════════════
   8. Mount / interactions / destroy
   ═══════════════════════════════════════════════════════════════════════════ */

test('mountMindMapNotesLab returns noop controller for missing container', () => {
  const noop = mountMindMapNotesLab(null);
  assert.equal(noop.loadPreset('trip-to-tokyo'), false);
  assert.equal(noop.selectNode('tokyo'), false);
  assert.equal(noop.addChildNode('tokyo', 'X'), null);
  assert.equal(noop.toggleCollapse('tokyo'), false);
  assert.equal(noop.exportMermaid(), '');
  assert.deepEqual(noop.getState(), { mounted: false });
  assert.doesNotThrow(() => noop.destroy());
});

test('mountMindMapNotesLab renders stage, note card, checklist, form and Mermaid preview', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const lab = mountMindMapNotesLab(container);

  assert.equal(doc.head.children.length, 1, 'stylesheet injected');
  assert.equal(container.listenerCount('click'), 1);
  assert.equal(container.listenerCount('change'), 1);
  assert.equal(container.listenerCount('submit'), 1);

  const state = lab.getState();
  assert.equal(state.mounted, true);
  assert.equal(state.presetId, DEFAULT_MINDMAP_PRESET_ID);
  assert.equal(state.presetTitle, 'XREAL Aura OS Architecture');
  assert.equal(state.layoutMode, 'radial');
  assert.equal(state.selectedNodeId, 'aura-os');
  assert.equal(state.nodes.length, MINDMAP_PRESETS[DEFAULT_MINDMAP_PRESET_ID].nodes.length);

  const html = container.innerHTML;
  assert.ok(html.includes('<svg class="mmn-svg"'), 'SVG stage rendered');
  assert.ok(html.includes('data-mmn-node="aura-os"'));
  assert.ok(html.includes('data-mmn-preset'));
  assert.ok(html.includes('data-mmn-layout="radial"'));
  assert.ok(html.includes('data-mmn-layout="force"'));
  assert.ok(html.includes('mmn-note-body'));
  assert.ok(html.includes('mmn-check-row'));
  assert.ok(html.includes('data-mmn-check-line='));
  assert.ok(html.includes('data-mmn-add-form'));
  assert.ok(html.includes('data-mmn-new-label'));
  assert.ok(html.includes('data-mmn-mermaid'));
  assert.ok(html.includes('mmn-wikilink'));
  assert.ok(html.includes('&#91;&#91;') === false, 'wikilinks rendered as buttons, not raw');

  assert.equal(lab.exportMermaid(), state.mermaid);
  assert.ok(state.mermaid.startsWith('mindmap'));
  assert.ok(state.mermaid.includes('XREAL Aura OS'));

  lab.destroy();
});

test('loadPreset switches graphs and rejects unknown presets', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const lab = mountMindMapNotesLab(container);

  assert.equal(lab.loadPreset('trip-to-tokyo'), true);
  let state = lab.getState();
  assert.equal(state.presetId, 'trip-to-tokyo');
  assert.equal(state.presetTitle, 'Trip to Tokyo');
  assert.equal(state.selectedNodeId, 'tokyo');
  assert.ok(state.nodes.some((node) => node.id === 'kamakura'));
  assert.ok(container.innerHTML.includes('Trip to Tokyo'));

  assert.equal(lab.loadPreset('product-launch-sprint'), true);
  state = lab.getState();
  assert.equal(state.presetTitle, 'Product Launch Sprint');
  assert.ok(state.nodes.some((node) => node.id === 'runbook'));

  assert.equal(lab.loadPreset('does-not-exist'), false);
  assert.equal(lab.getState().presetTitle, 'Product Launch Sprint');

  assert.equal(lab.loadPreset({ id: 'custom-graph', title: 'Custom', nodes: [{ id: 'r', label: 'R' }, { id: 'c', label: 'C' }], edges: [{ from: 'r', to: 'c' }] }), true);
  state = lab.getState();
  assert.equal(state.presetTitle, 'Custom');
  assert.deepEqual(state.collapsed, []);
  assert.equal(lab.getState().nodes.length, 2);
  assert.equal(lab.selectNode('c'), true);
  assert.equal(lab.getState().selectedNodeId, 'c');
  assert.equal(lab.selectNode('missing'), false);

  lab.destroy();
});

test('addChildNode appends edge, selects child, generates unique ids and updates markup', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const lab = mountMindMapNotesLab(container);
  const before = lab.getState().nodes.length;

  const added = lab.addChildNode('spatial', 'Spatial Input Router');
  assert.ok(added);
  assert.equal(added.id, 'spatial-input-router');
  assert.equal(added.label, 'Spatial Input Router');

  let state = lab.getState();
  assert.equal(state.nodes.length, before + 1);
  assert.equal(state.selectedNodeId, 'spatial-input-router');
  assert.ok(state.edges.some((edge) => edge.from === 'spatial' && edge.to === 'spatial-input-router'));
  assert.ok(state.note.includes('Parent: [[Spatial Window Manager]]'));
  assert.ok(state.visibleNodeIds.includes('spatial-input-router'));
  assert.ok(container.innerHTML.includes('Spatial Input Router'));
  assert.ok(container.innerHTML.includes('data-mmn-node="spatial-input-router"'));

  const duplicate = lab.addChildNode('spatial', 'Spatial Input Router');
  assert.equal(duplicate.id, 'spatial-input-router-2');

  assert.equal(lab.addChildNode('spatial', '   '), null, 'blank labels rejected');
  const fallback = lab.addChildNode('unknown-parent', 'Falls Back To Selected');
  assert.equal(fallback.id, 'falls-back-to-selected');
  assert.ok(lab.getState().edges.some((edge) => edge.from === 'spatial-input-router-2' && edge.to === 'falls-back-to-selected'));

  // Preset data remains untouched after mutations.
  assert.ok(!MINDMAP_PRESETS[DEFAULT_MINDMAP_PRESET_ID].nodes.some((node) => node.id === 'spatial-input-router'));
  assert.ok(!MINDMAP_PRESETS[DEFAULT_MINDMAP_PRESET_ID].edges.some((edge) => edge.to === 'spatial-input-router'));

  lab.destroy();
});

test('toggleCollapse hides descendants, updates visible ids and expands again', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const lab = mountMindMapNotesLab(container);
  const initial = lab.getState();
  assert.ok(initial.visibleNodeIds.includes('layouts'));
  assert.ok(initial.visibleNodeIds.includes('hibernation'));

  // Select a descendant first; collapsing an ancestor must move selection up.
  assert.equal(lab.selectNode('layouts'), true);
  assert.equal(lab.toggleCollapse('spatial'), true);

  let state = lab.getState();
  assert.deepEqual(state.collapsed, ['spatial']);
  assert.equal(state.selectedNodeId, 'spatial');
  assert.ok(!state.visibleNodeIds.includes('layouts'));
  assert.ok(!state.visibleNodeIds.includes('hibernation'));
  assert.ok(state.visibleNodeIds.includes('spatial'));
  assert.ok(!container.innerHTML.includes('data-mmn-node="layouts"'));
  assert.ok(container.innerHTML.includes('Expand subtree'));

  // Leaf nodes cannot collapse.
  assert.equal(lab.toggleCollapse('wasm'), false);
  assert.equal(lab.toggleCollapse('nope'), false);

  assert.equal(lab.toggleCollapse('spatial'), false, 'returns false when expanded again');
  state = lab.getState();
  assert.deepEqual(state.collapsed, []);
  assert.ok(state.visibleNodeIds.includes('layouts'));
  assert.ok(container.innerHTML.includes('Collapse subtree'));

  lab.destroy();
});

test('clickable checklists toggle Markdown and checkbox markup', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const lab = mountMindMapNotesLab(container);

  const beforeState = lab.getState();
  const lineIdx = firstChecklistLineIndex(beforeState.note);
  assert.ok(lineIdx >= 0);
  const beforeLine = beforeState.note.split('\n')[lineIdx];
  const wasChecked = /\[[xX]\]/.test(beforeLine);

  container.dispatch('change', {
    target: makeTarget({ 'data-mmn-check-line': String(lineIdx) }),
  });

  const afterState = lab.getState();
  const afterLine = afterState.note.split('\n')[lineIdx];
  assert.equal(/\[[xX]\]/.test(afterLine), !wasChecked, 'markdown checkbox flipped');
  assert.notEqual(afterState.note, beforeState.note);
  assert.equal(afterState.selectedNodeId, beforeState.selectedNodeId);

  // Toggling the same line restores the original note.
  container.dispatch('change', {
    target: makeTarget({ 'data-mmn-check-line': String(lineIdx) }),
  });
  assert.equal(lab.getState().note, beforeState.note);

  // Non-checklist line is a no-op but does not throw.
  container.dispatch('change', {
    target: makeTarget({ 'data-mmn-check-line': '0' }),
  });
  assert.equal(lab.getState().note, beforeState.note);

  // Frozen preset remains immutable.
  const presetRoot = MINDMAP_PRESETS[DEFAULT_MINDMAP_PRESET_ID].nodes[0];
  assert.equal(presetRoot.note, beforeState.note);

  lab.destroy();
});

test('layout toggle, wikilink navigation, preset change and add-child submit work via delegation', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const lab = mountMindMapNotesLab(container);

  // Layout toggle -> force, then radial.
  container.dispatch('click', { target: makeTarget({ 'data-mmn-layout': 'force' }) });
  assert.equal(lab.getState().layoutMode, 'force');
  assert.ok(container.innerHTML.includes('Force-directed layout'));
  assert.ok(container.innerHTML.includes('mmn-toggle-btn is-active" data-mmn-layout="force"'));
  const forcePositions = lab.getState().nodes.length;
  assert.ok(forcePositions > 0);

  container.dispatch('click', { target: makeTarget({ 'data-mmn-layout': 'radial' }) });
  assert.equal(lab.getState().layoutMode, 'radial');
  assert.ok(container.innerHTML.includes('Radial tree layout'));

  // Wikilink click navigates to the linked node by label.
  container.dispatch('click', { target: makeTarget({ 'data-mmn-wikilink': 'Optics & X1S Pipeline' }) });
  assert.equal(lab.getState().selectedNodeId, 'optics');
  assert.equal(lab.getState().selectedLabel, 'Optics & X1S Pipeline');

  // Unknown wikilink is a safe no-op.
  container.dispatch('click', { target: makeTarget({ 'data-mmn-wikilink': 'Missing Note' }) });
  assert.equal(lab.getState().selectedNodeId, 'optics');

  // Node click selects.
  container.dispatch('click', { target: makeTarget({ 'data-mmn-node': 'voice' }) });
  assert.equal(lab.getState().selectedNodeId, 'voice');

  // Collapse via click inside SVG subtree.
  container.dispatch('click', { target: makeTarget({ 'data-mmn-collapse': 'voice' }) });
  assert.deepEqual(lab.getState().collapsed, ['voice']);

  // Preset select change.
  container.dispatch('change', {
    target: makeTarget({ 'data-mmn-preset': '' }, { value: 'trip-to-tokyo' }),
  });
  assert.equal(lab.getState().presetTitle, 'Trip to Tokyo');
  assert.equal(lab.getState().selectedNodeId, 'tokyo');

  // Add-child form submit.
  container._input = { value: 'Onsen Etiquette' };
  container.dispatch('submit', { target: makeTarget({ 'data-mmn-add-form': '' }) });
  let state = lab.getState();
  assert.equal(state.selectedNodeId, 'onsen-etiquette');
  assert.ok(state.nodes.some((node) => node.id === 'onsen-etiquette' && node.label === 'Onsen Etiquette'));
  assert.ok(state.edges.some((edge) => edge.from === 'tokyo' && edge.to === 'onsen-etiquette'));

  // Blank submit is ignored.
  container._input = { value: '   ' };
  const countBefore = state.nodes.length;
  container.dispatch('submit', { target: makeTarget({ 'data-mmn-add-form': '' }) });
  assert.equal(lab.getState().nodes.length, countBefore);

  // Export contains the newly added node label.
  assert.ok(lab.exportMermaid().includes('Onsen Etiquette'));

  lab.destroy();
});

test('destroy removes listeners, clears markup and makes controller inert', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const lab = mountMindMapNotesLab(container);
  assert.ok(container.innerHTML.length > 0);

  lab.destroy();
  assert.equal(container.innerHTML, '');
  assert.equal(container.listenerCount('click'), 0);
  assert.equal(container.listenerCount('change'), 0);
  assert.equal(container.listenerCount('submit'), 0);
  assert.equal(container.classList.contains('mmn-destroyed'), true);

  assert.equal(lab.loadPreset('trip-to-tokyo'), false);
  assert.equal(lab.selectNode('optics'), false);
  assert.equal(lab.addChildNode('aura-os', 'Nope'), null);
  assert.equal(lab.toggleCollapse('aura-os'), false);
  assert.doesNotThrow(() => lab.destroy(), 'destroy is idempotent');
  assert.equal(container.innerHTML, '');
});

test('mountMindMapNotesLab resolves string selector when document is available', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const previous = globalThis.document;
  globalThis.document = {
    ...doc,
    querySelector(selector) {
      return selector === '#lab' ? container : null;
    },
  };
  try {
    const lab = mountMindMapNotesLab('#lab', { preset: 'product-launch-sprint', layout: 'force' });
    const state = lab.getState();
    assert.equal(state.presetTitle, 'Product Launch Sprint');
    assert.equal(state.layoutMode, 'force');
    lab.destroy();

    const missing = mountMindMapNotesLab('#missing');
    assert.equal(missing.getState().mounted, false);
  } finally {
    if (previous === undefined) delete globalThis.document;
    else globalThis.document = previous;
  }
});
