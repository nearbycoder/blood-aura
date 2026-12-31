// Blood Aura — Compiled WASM XR Benchmark Charts tests.
// Covers the frozen 12-world dataset, fleet summary math, sorting/filtering,
// headroom table math, accessible SVG builders, live timing probe, scoped CSS,
// and mock-DOM mount/interaction/destroy behaviour. Zero external deps.

import test from 'node:test';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

import {
  FRAME_BUDGET_US,
  P99_BUDGET_LIMIT_RATIO,
  WASM_BENCHMARK_DATASET,
  BENCHMARK_BY_ID,
  BENCH_METRICS,
  BENCH_FILTERS,
  WASM_BENCH_STYLE_ID,
  WASM_BENCH_CSS,
  escapeHtml,
  escapeXml,
  formatInt,
  formatMicros,
  formatKb,
  formatPct,
  getBudgetUs,
  getGzipBytes,
  getPageGrowth,
  getHeadroomRatio,
  normalizeMetricId,
  normalizeFilterId,
  computeFleetSummary,
  sortBenchmarkEntries,
  filterBenchmarkEntries,
  computeBudgetHeadroomRows,
  buildBudgetHeadroomTable,
  buildFrameTimeBarSvg,
  buildSizeComparisonSvg,
  runLiveTimingProbe,
  ensureWasmBenchStyles,
  mountWasmBenchCharts,
  default as defaultExport,
} from '../site/js/wasm-bench-charts.js';

/* ─────────────────────────────────────────────────────────────────────────────
   Fixtures & helpers
   ───────────────────────────────────────────────────────────────────────────── */

const manifest = JSON.parse(readFileSync(new URL('../site/assets/site-stats.json', import.meta.url)));
const EXPECTED_WORLDS = [
  { id: 'blood-aura', name: 'Blood Aura Stage', targetHz: 120, meanUs: 8.8, p99Us: 14.9, rawBytes: 259882 },
  { id: 'aura-pulse', name: 'Aura Pulse', targetHz: 120, meanUs: 6.3, p99Us: 10.0, rawBytes: 148581 },
  { id: 'aura-cinema', name: 'Aura Cinema', targetHz: 90, meanUs: 13.8, p99Us: 22.5, rawBytes: 246246 },
  { id: 'aura-zen', name: 'Aura Zen Garden', targetHz: 90, meanUs: 11.8, p99Us: 17.2, rawBytes: 167094 },
  { id: 'aura-solar', name: 'Aura Solar Orrery', targetHz: 120, meanUs: 6.7, p99Us: 10.9, rawBytes: 138767 },
  { id: 'aura-beats', name: 'Aura Beat Grid', targetHz: 120, meanUs: 7.2, p99Us: 13.6, rawBytes: 146946 },
  { id: 'aura-whiteboard', name: 'Aura Whiteboard 3D', targetHz: 120, meanUs: 5.8, p99Us: 9.7, rawBytes: 145468 },
  { id: 'aura-tabletop', name: 'Aura Tabletop Chess', targetHz: 90, meanUs: 5.6, p99Us: 9.3, rawBytes: 143847 },
  { id: 'aura-cyberdeck', name: 'Aura Cyber Deck', targetHz: 120, meanUs: 9.3, p99Us: 16.1, rawBytes: 177303 },
  { id: 'aura-earth', name: 'Aura Earth', targetHz: 90, meanUs: 7.1, p99Us: 11.6, rawBytes: 167570 },
  { id: 'aura-synth', name: 'Aura Synth', targetHz: 120, meanUs: 12.6, p99Us: 20.4, rawBytes: 150623 },
  { id: 'aura-studio3d', name: 'Aura Studio 3D', targetHz: 120, meanUs: 7.3, p99Us: 12.4, rawBytes: 157448 },
];

function assertWellFormedXml(xml, label = 'svg') {
  assert.equal(typeof xml, 'string', `${label} is a string`);
  assert.ok(xml.startsWith('<svg'), `${label} starts with <svg`);
  assert.ok(xml.trimEnd().endsWith('</svg>'), `${label} closes </svg>`);

  const badAmp = /&(?!(?:amp|lt|gt|quot|apos|#\d+|#x[0-9a-fA-F]+);)/.exec(xml);
  assert.equal(badAmp, null, `${label} escapes every ampersand`);

  const stack = [];
  const tagRe = /<(\/?)([a-zA-Z][\w:-]*)((?:"[^"]*"|'[^']*'|[^>"'])*?)(\/?)>/g;
  let match;
  let tags = 0;
  while ((match = tagRe.exec(xml))) {
    tags += 1;
    const [, closing, name, attrs, selfClosing] = match;
    assert.equal((attrs.match(/"/g) || []).length % 2, 0, `${label} <${name}> has balanced double quotes`);
    if (closing) {
      assert.ok(stack.length > 0, `${label} unexpected closing </${name}>`);
      const open = stack.pop();
      assert.equal(open, name, `${label} mismatched </${name}> against <${open}>`);
    } else if (!selfClosing) {
      stack.push(name);
    }
  }
  assert.ok(tags > 4, `${label} contains meaningful XML elements`);
  assert.deepEqual(stack, [], `${label} closes every tag`);
  const textBetweenTags = xml.replace(tagRe, '');
  assert.ok(!/[<>]/.test(textBetweenTags), `${label} has no unescaped angle brackets in text`);
}

function stripCssComments(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '');
}

function createFakeDocument() {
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
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    _headChildren: headChildren,
  };
  return doc;
}

function createFakeContainer(doc) {
  const listeners = new Map();
  const detailEl = { innerHTML: '' };
  let html = '';
  return {
    ownerDocument: doc || null,
    get innerHTML() {
      return html;
    },
    set innerHTML(value) {
      html = String(value);
      detailEl.innerHTML = '';
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector(selector) {
      if (selector === '[data-wbc-detail]') {
        return html.includes('data-wbc-detail') ? detailEl : null;
      }
      return null;
    },
    querySelectorAll() {
      return [];
    },
    _listeners: listeners,
    _detail: detailEl,
    _dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    _listenerCount() {
      let count = 0;
      for (const list of listeners.values()) count += list.length;
      return count;
    },
  };
}

function makeTarget(attrs = {}) {
  return {
    getAttribute(name) {
      return Object.prototype.hasOwnProperty.call(attrs, name) ? attrs[name] : null;
    },
    closest(selector) {
      const m = /^\[([a-z0-9-]+)\]$/i.exec(selector);
      if (m && Object.prototype.hasOwnProperty.call(attrs, m[1])) return this;
      return null;
    },
  };
}

function click(container, attrs) {
  container._dispatch('click', { target: makeTarget(attrs), preventDefault() {} });
}

function hover(container, attrs) {
  container._dispatch('mouseover', { target: makeTarget(attrs) });
}

function focusIn(container, attrs) {
  container._dispatch('focusin', { target: makeTarget(attrs) });
}

function makeStepClock(stepMs = 0.004) {
  let t = 0;
  return () => {
    t += stepMs;
    return t;
  };
}

function mountDefault(options = {}) {
  const doc = createFakeDocument();
  const container = createFakeContainer(doc);
  const api = mountWasmBenchCharts(container, options);
  return { doc, container, api };
}

/* ─────────────────────────────────────────────────────────────────────────────
   1. Module surface & frozen dataset
   ───────────────────────────────────────────────────────────────────────────── */

test('module exports all required pure helpers, dataset, CSS and mount', () => {
  assert.equal(defaultExport, mountWasmBenchCharts);
  const exportsMap = {
    computeFleetSummary,
    sortBenchmarkEntries,
    buildFrameTimeBarSvg,
    buildSizeComparisonSvg,
    buildBudgetHeadroomTable,
    mountWasmBenchCharts,
    ensureWasmBenchStyles,
    runLiveTimingProbe,
  };
  for (const [name, fn] of Object.entries(exportsMap)) {
    assert.equal(typeof fn, 'function', `${name} is exported as a function`);
  }
  assert.ok(Array.isArray(WASM_BENCHMARK_DATASET));
  assert.equal(WASM_BENCHMARK_DATASET.length, manifest.wasmWorldsCount);
  assert.equal(typeof WASM_BENCH_CSS, 'string');
  assert.equal(WASM_BENCH_STYLE_ID, 'wasm-bench-charts-styles');
});

test('WASM_BENCHMARK_DATASET contains the exact 12 verified worlds and metrics', () => {
  assert.equal(WASM_BENCHMARK_DATASET.length, 12);
  assert.deepEqual(
    WASM_BENCHMARK_DATASET.map((entry) => entry.id),
    EXPECTED_WORLDS.map((entry) => entry.id),
  );

  for (let i = 0; i < EXPECTED_WORLDS.length; i += 1) {
    const actual = WASM_BENCHMARK_DATASET[i];
    const expected = EXPECTED_WORLDS[i];
    assert.equal(actual.id, expected.id);
    assert.equal(actual.name, expected.name);
    assert.equal(actual.targetHz, expected.targetHz);
    assert.equal(actual.meanUs, expected.meanUs);
    assert.equal(actual.p99Us, expected.p99Us);
    assert.equal(actual.rawBytes, expected.rawBytes);
    const binary = manifest.wasmWorlds.find((entry) => entry.id === actual.id);
    assert.equal(actual.rawBytes, binary.rawBytes);
    assert.equal(actual.gzipBytes, binary.gzipBytes);
    assert.equal(actual.gzipKb, binary.gzipBytes / 1000);
    assert.equal(actual.pageGrowth, 0);
    assert.equal(actual.pageGrowthPages, 0);
    assert.equal(actual.frameBudgetUs, expected.targetHz === 120 ? 8333.33 : 11111.11);
    assert.equal(actual.budgetUs, actual.frameBudgetUs);
    assert.ok(actual.p99Us > actual.meanUs, `${actual.id} p99 exceeds mean`);
    assert.ok(actual.p99Us < actual.frameBudgetUs, `${actual.id} p99 inside budget`);
    assert.ok((actual.p99Us / actual.frameBudgetUs) * 100 < 0.5, `${actual.id} uses < 0.5% of budget`);
    assert.ok(actual.p99Us <= actual.frameBudgetUs * P99_BUDGET_LIMIT_RATIO, `${actual.id} passes 50% p99 gate`);
    assert.ok(actual.shortLabel && actual.shortLabel.length > 2);
  }

  assert.equal(FRAME_BUDGET_US[120], 8333.33);
  assert.equal(FRAME_BUDGET_US[90], 11111.11);
  assert.equal(P99_BUDGET_LIMIT_RATIO, 0.5);
  assert.equal(BENCH_METRICS.length, 4);
  assert.deepEqual(
    BENCH_METRICS.map((metric) => metric.label),
    ['p99 Frame Time', 'Mean Frame Time', 'Gzip Footprint', '120Hz Headroom'],
  );
  assert.deepEqual(
    BENCH_FILTERS.map((filter) => filter.id),
    ['all', '120', '90'],
  );
});

test('dataset and nested entries are deeply frozen and BY_ID mirrors all 12 worlds', () => {
  assert.ok(Object.isFrozen(WASM_BENCHMARK_DATASET));
  assert.ok(Object.isFrozen(BENCHMARK_BY_ID));
  assert.equal(Object.keys(BENCHMARK_BY_ID).length, 12);
  for (const entry of WASM_BENCHMARK_DATASET) {
    assert.ok(Object.isFrozen(entry), `${entry.id} is frozen`);
    assert.equal(BENCHMARK_BY_ID[entry.id], entry);
    assert.throws(() => {
      entry.p99Us = 999;
    }, TypeError);
  }
  assert.throws(() => {
    WASM_BENCHMARK_DATASET.push({ id: 'mutant' });
  }, TypeError);
});

test('helper accessors and formatters handle dataset and edge values', () => {
  const blood = BENCHMARK_BY_ID['blood-aura'];
  assert.equal(getBudgetUs(blood), 8333.33);
  assert.equal(getBudgetUs({ targetHz: 120 }), 8333.33);
  assert.equal(getBudgetUs({ targetHz: 60 }), 1_000_000 / 60);
  assert.equal(getBudgetUs(null), 0);
  assert.equal(getGzipBytes(blood), 98984);
  assert.equal(getGzipBytes({ gzipKb: 10 }), 10000);
  assert.equal(getGzipBytes(null), 0);
  assert.equal(getPageGrowth(blood), 0);
  assert.equal(getPageGrowth({ pageGrowthPages: 2 }), 2);
  assert.equal(getPageGrowth(null), 0);
  assert.equal(getHeadroomRatio(blood), 8333.33 / 14.9);
  assert.equal(getHeadroomRatio({ p99Us: 0, frameBudgetUs: 8333.33 }), 0);

  assert.equal(escapeHtml('<script>"a" & \'b\'</script>'), '&lt;script&gt;&quot;a&quot; &amp; &#39;b&#39;&lt;/script&gt;');
  assert.equal(escapeXml('<x>'), '&lt;x&gt;');
  assert.equal(escapeHtml(null), '');
  assert.equal(formatInt(1671104), '1,671,104');
  assert.equal(formatInt(NaN), '0');
  assert.equal(formatMicros(17.2), '17.2 µs');
  assert.equal(formatMicros(undefined), '—');
  assert.equal(formatKb(58.7), '58.7 KB');
  assert.equal(formatKb(Infinity), '—');
  assert.equal(formatPct(0.2064), '0.21%');
  assert.equal(formatPct('x'), '—');

  assert.equal(normalizeMetricId('p99'), 'p99');
  assert.equal(normalizeMetricId('p99Us'), 'p99');
  assert.equal(normalizeMetricId('meanUs'), 'mean');
  assert.equal(normalizeMetricId('gzipKb'), 'gzip');
  assert.equal(normalizeMetricId('120Hz Headroom'), 'headroom');
  assert.equal(normalizeMetricId('bogus'), null);
  assert.equal(normalizeMetricId(undefined), 'p99');
  assert.equal(normalizeFilterId('all'), 'all');
  assert.equal(normalizeFilterId('All 9'), 'all');
  assert.equal(normalizeFilterId('All 12'), 'all');
  assert.equal(normalizeFilterId('120Hz'), '120');
  assert.equal(normalizeFilterId(120), '120');
  assert.equal(normalizeFilterId('90 Hz'), '90');
  assert.equal(normalizeFilterId('144'), null);
});

/* ─────────────────────────────────────────────────────────────────────────────
   2. Fleet summary
   ───────────────────────────────────────────────────────────────────────────── */

test('computeFleetSummary produces exact totals, extremes, headroom and zero-leak label', () => {
  const summary = computeFleetSummary();
  assert.equal(summary.count, 12);
  assert.equal(summary.totalRawBytes, 2049775);
  assert.equal(summary.totalRawMb, 2.05);
  assert.equal(summary.totalGzipKb, 798.6);
  assert.equal(summary.totalGzipKB, 798.6);
  assert.equal(summary.totalGzipBytes, 798555);
  assert.equal(summary.totalGrowthPages, 0);
  assert.equal(summary.zeroLeakCount, 12);
  assert.equal(summary.zeroLeakLabel, '12/12');
  assert.equal(summary.allZeroLeak, true);
  assert.equal(summary.allWithinBudget, true);

  assert.equal(summary.fastestWorld.id, 'aura-tabletop');
  assert.equal(summary.fastestWorld.name, 'Aura Tabletop Chess');
  assert.equal(summary.fastestWorld.meanUs, 5.6);
  assert.equal(summary.fastestWorld.p99Us, 9.3);
  assert.equal(summary.fastestId, 'aura-tabletop');
  assert.equal(summary.fastestName, 'Aura Tabletop Chess');

  assert.equal(summary.highestP99.id, 'aura-cinema');
  assert.equal(summary.highestP99.p99Us, 22.5);
  assert.equal(summary.highestP99Id, 'aura-cinema');
  assert.equal(summary.highestP99Name, 'Aura Cinema');

  assert.equal(summary.maxHeadroomRatio, 1194.74);
  assert.equal(summary.maxHeadroomWorld.id, 'aura-tabletop');
  assert.equal(summary.maxHeadroomWorld.ratio, 1194.74);
  assert.equal(summary.minHeadroomRatio, 408.50);
  assert.equal(summary.minHeadroomWorld.id, 'aura-synth');
  assert.equal(summary.maxP99BudgetPct, 0.2448);
  assert.equal(summary.averageMeanUs, 8.53);
  assert.equal(summary.averageP99Us, 14.05);
});

test('computeFleetSummary handles empty arrays and non-zero growth entries safely', () => {
  const empty = computeFleetSummary([]);
  assert.equal(empty.count, 0);
  assert.equal(empty.totalRawBytes, 0);
  assert.equal(empty.totalGzipKb, 0);
  assert.equal(empty.totalGzipBytes, 0);
  assert.equal(empty.fastestWorld, null);
  assert.equal(empty.highestP99, null);
  assert.equal(empty.maxHeadroomWorld, null);
  assert.equal(empty.maxHeadroomRatio, 0);
  assert.equal(empty.zeroLeakCount, 0);
  assert.equal(empty.zeroLeakLabel, '0/0');
  assert.equal(empty.allZeroLeak, false);
  assert.equal(empty.allWithinBudget, false);
  assert.equal(computeFleetSummary(null).count, 0);

  const custom = computeFleetSummary([
    { id: 'a', name: 'Alpha', targetHz: 120, frameBudgetUs: 8333.33, meanUs: 5, p99Us: 10, rawBytes: 1024, gzipKb: 1, pageGrowth: 0 },
    { id: 'b', name: 'Beta', targetHz: 90, frameBudgetUs: 11111.11, meanUs: 12, p99Us: 30, rawBytes: 2048, gzipKb: 2, pageGrowth: 3 },
  ]);
  assert.equal(custom.count, 2);
  assert.equal(custom.totalRawBytes, 3072);
  assert.equal(custom.totalGzipKb, 3);
  assert.equal(custom.totalGrowthPages, 3);
  assert.equal(custom.zeroLeakCount, 1);
  assert.equal(custom.zeroLeakLabel, '1/2');
  assert.equal(custom.allZeroLeak, false);
  assert.equal(custom.fastestWorld.id, 'a');
  assert.equal(custom.highestP99.id, 'b');
  assert.equal(custom.maxHeadroomRatio, 833.33);
});

test('computeFleetSummary tie-breaks deterministically by id', () => {
  const tied = computeFleetSummary([
    { id: 'b', name: 'B', targetHz: 120, frameBudgetUs: 8333.33, meanUs: 5, p99Us: 10, rawBytes: 1, gzipKb: 1, pageGrowth: 0 },
    { id: 'a', name: 'A', targetHz: 120, frameBudgetUs: 8333.33, meanUs: 5, p99Us: 10, rawBytes: 1, gzipKb: 1, pageGrowth: 0 },
  ]);
  assert.equal(tied.fastestWorld.id, 'a');
  assert.equal(tied.highestP99.id, 'a');
  assert.equal(tied.maxHeadroomWorld.id, 'a');
  assert.equal(tied.minHeadroomWorld.id, 'a');
});

/* ─────────────────────────────────────────────────────────────────────────────
   3. Sorting, filtering, headroom math & table
   ───────────────────────────────────────────────────────────────────────────── */

test('sortBenchmarkEntries supports all five metrics ascending and descending', () => {
  const p99Asc = sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'p99Us').map((entry) => entry.id);
  assert.deepEqual(p99Asc, [
    'aura-tabletop',
    'aura-whiteboard',
    'aura-pulse',
    'aura-solar',
    'aura-earth',
    'aura-studio3d',
    'aura-beats',
    'blood-aura',
    'aura-cyberdeck',
    'aura-zen',
    'aura-synth',
    'aura-cinema',
  ]);
  assert.deepEqual(
    sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'p99Us', 'desc').map((entry) => entry.id),
    [...p99Asc].reverse(),
  );

  const meanAsc = sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'meanUs').map((entry) => entry.id);
  assert.deepEqual(meanAsc, [
    'aura-tabletop',
    'aura-whiteboard',
    'aura-pulse',
    'aura-solar',
    'aura-earth',
    'aura-beats',
    'aura-studio3d',
    'blood-aura',
    'aura-cyberdeck',
    'aura-zen',
    'aura-synth',
    'aura-cinema',
  ]);

  assert.deepEqual(
    sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'gzipKb').map((entry) => entry.id),
    [
      'aura-solar',
      'aura-whiteboard',
      'aura-beats',
      'aura-pulse',
      'aura-tabletop',
      'aura-synth',
      'aura-studio3d',
      'aura-earth',
      'aura-cyberdeck',
      'aura-zen',
      'aura-cinema',
      'blood-aura',
    ],
  );

  const headroomAsc = sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'headroom').map((entry) => entry.id);
  assert.deepEqual(headroomAsc, [
    'aura-synth',
    'aura-cinema',
    'aura-cyberdeck',
    'blood-aura',
    'aura-beats',
    'aura-zen',
    'aura-studio3d',
    'aura-solar',
    'aura-pulse',
    'aura-whiteboard',
    'aura-earth',
    'aura-tabletop',
  ]);
  const headroomDesc = sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'headroom', 'desc').map((entry) => entry.id);
  assert.deepEqual(headroomDesc, [...headroomAsc].reverse());
  assert.deepEqual(headroomDesc.slice(0, 3), ['aura-tabletop', 'aura-earth', 'aura-whiteboard']);

  assert.deepEqual(
    sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'targetHz').map((entry) => entry.id),
    [
      'aura-cinema',
      'aura-earth',
      'aura-tabletop',
      'aura-zen',
      'aura-beats',
      'aura-cyberdeck',
      'aura-pulse',
      'aura-solar',
      'aura-studio3d',
      'aura-synth',
      'aura-whiteboard',
      'blood-aura',
    ],
  );
  assert.equal(sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'headroom', 'descending')[0].id, 'aura-tabletop');
});

test('sortBenchmarkEntries is non-mutating and rejects unknown metric or direction', () => {
  const originalIds = WASM_BENCHMARK_DATASET.map((entry) => entry.id);
  const sorted = sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'gzipKb');
  assert.notEqual(sorted, WASM_BENCHMARK_DATASET);
  assert.deepEqual(
    WASM_BENCHMARK_DATASET.map((entry) => entry.id),
    originalIds,
  );
  assert.throws(() => sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'watts'), RangeError);
  assert.throws(() => sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'p99Us', 'sideways'), RangeError);
  assert.deepEqual(sortBenchmarkEntries(null, 'p99Us'), []);
});

test('filterBenchmarkEntries splits 120Hz / 90Hz and composes with sorting', () => {
  const all = filterBenchmarkEntries();
  assert.equal(all.length, 12);
  assert.notEqual(all, WASM_BENCHMARK_DATASET);

  const hz120 = filterBenchmarkEntries(WASM_BENCHMARK_DATASET, '120');
  assert.deepEqual(
    hz120.map((entry) => entry.id),
    [
      'blood-aura',
      'aura-pulse',
      'aura-solar',
      'aura-beats',
      'aura-whiteboard',
      'aura-cyberdeck',
      'aura-synth',
      'aura-studio3d',
    ],
  );
  assert.ok(hz120.every((entry) => entry.targetHz === 120));

  const hz90 = filterBenchmarkEntries(WASM_BENCHMARK_DATASET, '90');
  assert.deepEqual(
    hz90.map((entry) => entry.id),
    ['aura-cinema', 'aura-zen', 'aura-tabletop', 'aura-earth'],
  );
  assert.ok(hz90.every((entry) => entry.targetHz === 90));
  assert.equal(filterBenchmarkEntries(WASM_BENCHMARK_DATASET, '120Hz').length, 8);
  assert.equal(filterBenchmarkEntries(WASM_BENCHMARK_DATASET, 90).length, 4);
  assert.throws(() => filterBenchmarkEntries(WASM_BENCHMARK_DATASET, '72'), RangeError);

  const sorted90 = sortBenchmarkEntries(filterBenchmarkEntries(WASM_BENCHMARK_DATASET, '90'), 'headroom', 'desc');
  assert.deepEqual(
    sorted90.map((entry) => entry.id),
    ['aura-tabletop', 'aura-earth', 'aura-zen', 'aura-cinema'],
  );
});

test('headroom rows and table compute budget utilization for every world', () => {
  const rows = computeBudgetHeadroomRows();
  assert.equal(rows.length, 12);
  for (const row of rows) {
    const entry = BENCHMARK_BY_ID[row.id];
    const expectedPct = (entry.p99Us / entry.frameBudgetUs) * 100;
    assert.ok(Math.abs(row.p99BudgetPct - expectedPct) < 1e-4, `${row.id} p99 pct`);
    assert.ok(Math.abs(row.meanBudgetPct - (entry.meanUs / entry.frameBudgetUs) * 100) < 1e-4, `${row.id} mean pct`);
    assert.equal(row.underPointThreePercent, expectedPct < 0.3, `${row.id} under 0.3% flag`);
    assert.equal(row.zeroLeak, true);
    assert.equal(row.p99BudgetPct < 0.5, true);
    assert.ok(row.p99BudgetPct > 0);
    assert.equal(row.headroomRatio, Math.round((entry.frameBudgetUs / entry.p99Us + Number.EPSILON) * 100) / 100);
    assert.equal(row.budgetLabel, entry.targetHz === 120 ? '8,333 µs' : '11,111 µs');
  }
  const blood = rows.find((row) => row.id === 'blood-aura');
  assert.equal(blood.p99BudgetPctLabel, '0.18%');
  const cinema = rows.find((row) => row.id === 'aura-cinema');
  assert.equal(cinema.p99BudgetPct, 0.2025);
  assert.equal(cinema.p99BudgetPctLabel, '0.20%');
  const tabletop = rows.find((row) => row.id === 'aura-tabletop');
  assert.equal(tabletop.p99BudgetPctLabel, '0.08%');
  assert.equal(tabletop.headroomLabel, '1194.7×');
  const synth = rows.find((row) => row.id === 'aura-synth');
  assert.equal(synth.p99BudgetPct, 0.2448);
  assert.equal(synth.p99BudgetPctLabel, '0.24%');
  assert.equal(synth.headroomRatio, 408.50);
  assert.equal(synth.underPointThreePercent, true);
  const earth = rows.find((row) => row.id === 'aura-earth');
  assert.equal(earth.p99BudgetPct, 0.1044);
  assert.equal(earth.underPointThreePercent, true);
  assert.ok(Math.max(...rows.map((row) => row.p99BudgetPct)) < 0.5);
});

test('buildBudgetHeadroomTable renders all 12 worlds, percentages, notes and escapes content', () => {
  const table = buildBudgetHeadroomTable();
  assert.match(table, /^<table class="wbc-table"/);
  assert.ok(table.includes('aria-label="Refresh budget headroom and frame time utilization"'));
  assert.ok(table.includes('<caption class="wbc-table-caption">'));
  assert.equal((table.match(/<tr class="wbc-table-row/g) || []).length, 12);
  for (const entry of WASM_BENCHMARK_DATASET) {
    assert.ok(table.includes(`data-world-id="${entry.id}"`), `table includes ${entry.id}`);
    assert.ok(table.includes(entry.name), `table includes ${entry.name} name`);
  }
  assert.ok(table.includes('0.18%'));
  assert.ok(table.includes('0.20%'));
  assert.ok(table.includes('0.24%'));
  assert.ok(table.includes('8,333 µs'));
  assert.ok(table.includes('11,111 µs'));
  assert.ok(table.includes('Frame budget utilization for 12 compiled Blood XR worlds'));
  assert.ok(table.includes('All 12 worlds use under 0.3% of their frame budget at p99'));
  const slower = buildBudgetHeadroomTable([{ ...WASM_BENCHMARK_DATASET[0], p99Us: 35.5 }]);
  assert.ok(slower.includes('Worst p99 share in this view: 0.43% of its frame budget'));
  assert.ok(table.includes('12/12 with no page growth'));

  const highlighted = buildBudgetHeadroomTable(WASM_BENCHMARK_DATASET, { highlightId: 'aura-tabletop' });
  assert.match(highlighted, /class="wbc-table-row is-highlighted" data-world-id="aura-tabletop"/);

  const empty = buildBudgetHeadroomTable([]);
  assert.ok(empty.includes('No benchmark worlds match this filter.'));
  assert.ok(empty.includes('no worlds to display'));

  const unsafe = buildBudgetHeadroomTable([
    { id: 'x"><script>', name: '<img src=x onerror=1>', targetHz: 120, frameBudgetUs: 8333.33, meanUs: 1, p99Us: 2, rawBytes: 1, gzipKb: 1, pageGrowth: 0 },
  ]);
  assert.ok(!unsafe.includes('<script>'));
  assert.ok(!unsafe.includes('<img'));
  assert.ok(unsafe.includes('&lt;img src=x onerror=1&gt;'));
});

/* ─────────────────────────────────────────────────────────────────────────────
   4. SVG builders
   ───────────────────────────────────────────────────────────────────────────── */

test('buildFrameTimeBarSvg produces accessible, well-formed p99 chart with both budgets', () => {
  const svg = buildFrameTimeBarSvg(WASM_BENCHMARK_DATASET, { metric: 'p99Us' });
  assertWellFormedXml(svg, 'frame p99 svg');
  assert.match(svg, /<svg[^>]*role="img"[^>]*aria-label="p99 frame time in microseconds for 12 Blood Aura WASM XR worlds against 120 Hz \(8,333 µs\) and 90 Hz \(11,111 µs\) frame budgets"/);
  assert.ok(svg.includes('<title>'));
  assert.ok(svg.includes('<desc>'));
  assert.ok(svg.includes('id="wbc-frame-crimson"'));
  assert.ok(svg.includes('id="wbc-frame-cyan"'));
  assert.ok(svg.includes('fill="url(#wbc-frame-crimson)"'));
  assert.ok(svg.includes('120 Hz budget · 8,333 µs'));
  assert.ok(svg.includes('90 Hz budget · 11,111 µs'));
  assert.equal((svg.match(/class="wbc-bar[ "]/g) || []).length, 12);
  assert.equal((svg.match(/data-world-id="/g) || []).length, 12);
  for (const entry of WASM_BENCHMARK_DATASET) {
    assert.ok(svg.includes(`data-world-id="${entry.id}"`), `svg includes ${entry.id}`);
    assert.ok(svg.includes(`${entry.p99Us.toFixed(1)} µs`), `svg includes ${entry.p99Us} value label`);
    assert.ok(svg.includes(entry.shortLabel), `svg includes ${entry.shortLabel} axis label`);
  }
  assert.ok(svg.includes('role="img"'));
  assert.ok(svg.includes('viewBox="0 0 920 420"'));
});

test('buildFrameTimeBarSvg supports mean metric, customs sizes, highlights and empty state', () => {
  const meanSvg = buildFrameTimeBarSvg(WASM_BENCHMARK_DATASET, {
    metric: 'meanUs',
    highlightId: 'aura-solar',
    width: 640,
    height: 320,
    idPrefix: 'custom-prefix',
  });
  assertWellFormedXml(meanSvg, 'frame mean svg');
  assert.match(meanSvg, /aria-label="Mean frame time in microseconds for 12 Blood Aura WASM XR worlds/);
  assert.ok(meanSvg.includes('viewBox="0 0 640 320"'));
  assert.ok(meanSvg.includes('fill="url(#custom-prefix-frame-cyan)"'));
  assert.ok(meanSvg.includes('6.7 µs'));
  assert.ok(meanSvg.includes('13.8 µs'));
  assert.match(meanSvg, /<g class="wbc-bar is-highlighted" data-world-id="aura-solar"/);
  const otherBar = meanSvg.match(/<g class="wbc-bar"[^>]*data-world-id="blood-aura"[^>]*>[\s\S]*?<\/g>/);
  assert.ok(otherBar, 'blood-aura bar exists');
  assert.ok(otherBar[0].includes('opacity="0.55"'), 'non-highlighted bar is dimmed');

  const emptySvg = buildFrameTimeBarSvg([], { metric: 'p99' });
  assertWellFormedXml(emptySvg, 'empty frame svg');
  assert.match(emptySvg, /aria-label="No benchmark worlds to chart for p99 frame time"/);
  assert.equal((emptySvg.match(/data-world-id="/g) || []).length, 0);
  assert.ok(emptySvg.includes('No benchmark worlds match this filter'));

  const malicious = buildFrameTimeBarSvg(
    [
      {
        id: 'evil"><script>',
        name: 'A & B <img src=x onerror=1>',
        shortLabel: 'A & B',
        targetHz: 120,
        frameBudgetUs: 8333.33,
        meanUs: 1,
        p99Us: 2,
        rawBytes: 10,
        gzipKb: 1,
        pageGrowth: 0,
      },
    ],
    { highlightId: 'evil"><script>' },
  );
  assertWellFormedXml(malicious, 'malicious frame svg');
  assert.ok(!malicious.includes('<script>'));
  assert.ok(!malicious.includes('<img'));
  assert.ok(malicious.includes('A &amp; B &lt;img src=x onerror=1&gt;'));
});

test('buildSizeComparisonSvg renders raw vs gzip KB for all 12 WASMs and escapes data', () => {
  const svg = buildSizeComparisonSvg(WASM_BENCHMARK_DATASET);
  assertWellFormedXml(svg, 'size svg');
  assert.match(svg, /<svg[^>]*role="img"[^>]*aria-label="Raw and gzip payload size in kilobytes for 12 compiled Blood Aura WASM XR worlds"/);
  assert.ok(svg.includes('id="wbc-size-raw"'));
  assert.ok(svg.includes('id="wbc-size-gzip"'));
  assert.ok(svg.includes('fill="url(#wbc-size-raw)"'));
  assert.ok(svg.includes('fill="url(#wbc-size-gzip)"'));
  assert.ok(svg.includes('Raw WASM (KB)'));
  assert.ok(svg.includes('Gzip payload (KB)'));
  assert.equal((svg.match(/class="wbc-size-row[ "]/g) || []).length, 12);
  for (const entry of WASM_BENCHMARK_DATASET) {
    assert.ok(svg.includes(`data-world-id="${entry.id}"`));
    assert.ok(svg.includes(`${(entry.rawBytes / 1000).toFixed(1)} KB raw`), `${entry.id} raw label`);
    assert.ok(svg.includes(`${entry.gzipKb.toFixed(1)} KB gz`), `${entry.id} gzip label`);
  }
  assert.ok(svg.includes('259.9 KB raw'));
  assert.ok(svg.includes('99.0 KB gz'));

  const custom = buildSizeComparisonSvg(WASM_BENCHMARK_DATASET, {
    width: 700,
    height: 360,
    highlightId: 'aura-cinema',
    idPrefix: 'size-x',
  });
  assertWellFormedXml(custom, 'custom size svg');
  assert.ok(custom.includes('viewBox="0 0 700 360"'));
  assert.ok(custom.includes('url(#size-x-size-raw)'));
  assert.match(custom, /<g class="wbc-size-row is-highlighted" data-world-id="aura-cinema"/);

  const empty = buildSizeComparisonSvg([]);
  assertWellFormedXml(empty, 'empty size svg');
  assert.ok(empty.includes('No benchmark worlds match this filter'));
  assert.equal((empty.match(/data-world-id="/g) || []).length, 0);

  const unsafe = buildSizeComparisonSvg([
    {
      id: 'x" onclick="bad',
      name: '<b>Evil</b>',
      shortLabel: '<Evil & Co>',
      targetHz: 90,
      meanUs: 1,
      p99Us: 2,
      rawBytes: 1024,
      gzipKb: 1,
      pageGrowth: 0,
    },
  ]);
  assertWellFormedXml(unsafe, 'unsafe size svg');
  assert.ok(!unsafe.includes('<b>'));
  assert.ok(unsafe.includes('&lt;Evil &amp; Co&gt;'));
});

/* ─────────────────────────────────────────────────────────────────────────────
   5. Live timing probe
   ───────────────────────────────────────────────────────────────────────────── */

const readWorld = async (url, { signal }) => {
  signal?.throwIfAborted();
  assert.equal(url.protocol, 'file:');
  assert.match(url.pathname, /\/site\/xr\/[a-z0-9-]+\.wasm$/);
  return new Response(readFileSync(url), { headers: { 'Content-Type': 'application/wasm' } });
};

test('browser probe boots and steps each real world with no GPU and reports its own memory and draws', async () => {
  const results = await runLiveTimingProbe(WASM_BENCHMARK_DATASET, {
    samples: 6, now: makeStepClock(0.128), fetch: readWorld,
  });
  assert.equal(results.length, 12);
  for (const [i, result] of results.entries()) {
    const entry = WASM_BENCHMARK_DATASET[i];
    assert.equal(result.id, entry.id);
    assert.equal(result.name, entry.name);
    assert.equal(result.targetHz, entry.targetHz);
    assert.equal(result.frames, 6 * 32);
    assert.equal(result.batchSize, 32);
    assert.equal(result.measured, true);
    assert.equal(result.pageGrowth, 0);
    assert.ok(result.minDraws > 0 && result.minInstances > 0, entry.id);
    assert.equal(result.meanUs, 4);
    assert.equal(result.p99Us, 4);
  }
});

test('a stalled timer never produces fabricated results, and a coarse clock is batched', async () => {
  const entry = [WASM_BENCHMARK_DATASET[0]];
  await assert.rejects(runLiveTimingProbe(entry, { samples: 6, now: () => 12, fetch: readWorld }), /clock/i);
  let t = 0;
  const [result] = await runLiveTimingProbe(entry, {
    samples: 5, fetch: readWorld, now: () => (++t < 3 ? 0 : t * 0.64),
  });
  assert.equal(result.batchSize, 64);
  assert.equal(result.frames, 320);
  assert.equal(result.meanUs, 10);
  assert.equal(result.p99Us, 10);
});

test('timing probe rejects missing modules and invalid ids, honours abort, and skips an empty data set', async () => {
  assert.deepEqual(await runLiveTimingProbe([], { fetch: readWorld }), []);
  let downloads = 0;
  const fetch = async () => { downloads++; return new Response('missing', { status: 404 }); };
  await assert.rejects(runLiveTimingProbe([{ id: '../escape' }], { fetch }), /invalid/i);
  await assert.rejects(runLiveTimingProbe([{}], { fetch }), /invalid/i);
  await assert.rejects(runLiveTimingProbe(undefined, { fetch, signal: AbortSignal.abort() }), { name: 'AbortError' });
  assert.equal(downloads, 0);
  await assert.rejects(runLiveTimingProbe(undefined, { fetch }), /404/);
  assert.equal(downloads, 1);
});

/* ─────────────────────────────────────────────────────────────────────────────
   6. Scoped CSS
   ───────────────────────────────────────────────────────────────────────────── */

test('WASM_BENCH_CSS is balanced, fully scoped under .wbc-root and theme compliant', () => {
  const css = WASM_BENCH_CSS;
  assert.ok(css.length > 2000);
  assert.ok(css.includes('#04060b'));
  assert.ok(css.includes('#dc2626'));
  assert.ok(css.includes('#38bdf8'));
  assert.ok(css.includes('prefers-reduced-motion: reduce'));
  assert.ok(css.includes('reduced-motion'));
  assert.ok(!css.includes('undefined'));
  assert.ok(!css.includes('<<<<<<<') && !css.includes('>>>>>>>'));

  const stripped = stripCssComments(css);
  let braces = 0;
  let parens = 0;
  let quote = null;
  for (let i = 0; i < stripped.length; i += 1) {
    const ch = stripped[i];
    if (quote) {
      if (ch === '\\') {
        i += 1;
        continue;
      }
      if (ch === quote) quote = null;
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      continue;
    }
    if (ch === '{') braces += 1;
    else if (ch === '}') {
      braces -= 1;
      assert.ok(braces >= 0, `unexpected } at offset ${i}`);
    } else if (ch === '(') parens += 1;
    else if (ch === ')') {
      parens -= 1;
      assert.ok(parens >= 0, `unexpected ) at offset ${i}`);
    }
  }
  assert.equal(quote, null, 'CSS strings closed');
  assert.equal(braces, 0, 'CSS braces balanced');
  assert.equal(parens, 0, 'CSS parentheses balanced');

  const selectorRe = /([^{}]+)\{/g;
  let match;
  let selectorCount = 0;
  while ((match = selectorRe.exec(stripped))) {
    const prelude = match[1].trim();
    if (!prelude || prelude.startsWith('@')) continue;
    for (const selector of prelude.split(',')) {
      const trimmed = selector.trim();
      assert.ok(trimmed.startsWith('.wbc-root'), `selector "${trimmed}" is scoped under .wbc-root`);
      selectorCount += 1;
    }
  }
  assert.ok(selectorCount > 40, 'CSS contains substantial scoped rules');
});

test('ensureWasmBenchStyles injects one scoped style tag per document', () => {
  assert.equal(ensureWasmBenchStyles(null), null);
  assert.equal(ensureWasmBenchStyles({}), null);
  const doc = createFakeDocument();
  const first = ensureWasmBenchStyles(doc);
  assert.ok(first);
  assert.equal(first.tagName, 'STYLE');
  assert.equal(first.id, WASM_BENCH_STYLE_ID);
  assert.equal(first.textContent, WASM_BENCH_CSS);
  assert.equal(doc._headChildren.length, 1);

  const second = ensureWasmBenchStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1);
});

/* ─────────────────────────────────────────────────────────────────────────────
   7. Mount — validation, initial render, state
   ───────────────────────────────────────────────────────────────────────────── */

test('mountWasmBenchCharts rejects invalid containers without touching the DOM', () => {
  assert.equal(mountWasmBenchCharts(null), null);
  assert.equal(mountWasmBenchCharts(undefined), null);
  assert.equal(mountWasmBenchCharts({}), null);
  assert.equal(mountWasmBenchCharts('not-a-selector'), null);
});

test('mountWasmBenchCharts injects CSS once, renders controls/charts/detail, and exposes state', () => {
  const { doc, container, api } = mountDefault();
  assert.ok(api, 'api returned');
  for (const method of ['setMetric', 'setFilter', 'selectWorld', 'getState', 'destroy']) {
    assert.equal(typeof api[method], 'function', `${method} exposed`);
  }
  assert.equal(doc._headChildren.length, 1);
  assert.equal(doc._headChildren[0].id, WASM_BENCH_STYLE_ID);
  assert.equal(doc._headChildren[0].textContent, WASM_BENCH_CSS);

  const html = container.innerHTML;
  assert.ok(html.includes('class="wbc-root"'));
  assert.ok(html.includes('data-wbc-root'));
  assert.ok(html.includes('data-wbc-metric="p99"'));
  assert.ok(html.includes('data-wbc-filter="all"'));
  assert.ok(html.includes('data-wbc-live="false"'));

  for (const label of ['p99 Frame Time', 'Mean Frame Time', 'Gzip Footprint', '120Hz Headroom']) {
    assert.ok(html.includes(label), `metric pill ${label}`);
  }
  for (const label of ['All 12', '120Hz', '90Hz']) {
    assert.ok(html.includes(`>${label}</button>`), `filter pill ${label}`);
  }
  assert.ok(html.includes('Run WASM on this device'));
  assert.ok(html.includes('Sort: Ascending ↑'));
  assert.match(html, /data-wbc-action="metric" data-wbc-metric="p99" aria-pressed="true"/);
  assert.match(html, /data-wbc-action="filter" data-wbc-filter="all" aria-pressed="true"/);
  assert.equal((html.match(/data-world-id="/g) || []).length, 36, '12 world ids in each of both charts and the table');

  assert.ok(html.includes('wbc-frame-svg'));
  assert.ok(html.includes('role="img"'));
  assert.ok(html.includes('wbc-size-svg'));
  assert.ok(html.includes('class="wbc-table"'));
  assert.ok(html.includes('2,049,775 B'));
  assert.ok(html.includes('798.6 KB'));
  assert.ok(html.includes('12/12 with no page growth'));
  assert.ok(html.includes('data-wbc-selected-id="blood-aura"'));
  assert.ok(html.includes('Blood Aura Stage'));
  assert.ok(html.includes('14.9 µs'));
  assert.ok(html.includes('99.0 KB'));

  const state = api.getState();
  assert.equal(state.metric, 'p99');
  assert.equal(state.filter, 'all');
  assert.equal(state.sortAscending, true);
  assert.equal(state.selectedId, 'blood-aura');
  assert.equal(state.hoveredId, null);
  assert.equal(state.visibleCount, 12);
  assert.equal(state.totalCount, 12);
  assert.deepEqual(state.visibleIds, sortBenchmarkEntries(WASM_BENCHMARK_DATASET, 'p99Us').map((entry) => entry.id));
  assert.equal(state.live, null);
  assert.equal(state.probeRuns, 0);
  assert.equal(state.lastProbe, null);
  assert.equal(state.destroyed, false);
  assert.equal(state.summary.totalRawBytes, 2049775);
  assert.equal(state.summary.totalGzipKb, 798.6);
  assert.equal(state.summary.zeroLeakLabel, '12/12');

  // Mutating the state snapshot must not mutate internal state.
  state.summary.totalRawBytes = 0;
  state.visibleIds.push('mutated');
  assert.equal(api.getState().summary.totalRawBytes, 2049775);
  assert.equal(api.getState().visibleIds.includes('mutated'), false);
  assert.equal(container._listenerCount(), 5, 'delegated listeners attached for click/keyboard/mouseover/focusin/mouseleave');

  // Second mount on same document reuses the single injected style element.
  const secondContainer = createFakeContainer(doc);
  const secondApi = mountWasmBenchCharts(secondContainer, {});
  assert.ok(secondApi);
  assert.equal(doc._headChildren.length, 1);
  secondApi.destroy();
});

test('mount options configure initial metric, filter, sort and selection', () => {
  const { container, api } = mountDefault({
    metric: 'mean',
    filter: '90',
    sortAscending: false,
    selectedId: 'aura-zen',
  });
  const state = api.getState();
  assert.equal(state.metric, 'mean');
  assert.equal(state.filter, '90');
  assert.equal(state.sortAscending, false);
  assert.equal(state.selectedId, 'aura-zen');
  assert.deepEqual(state.visibleIds, ['aura-cinema', 'aura-zen', 'aura-earth', 'aura-tabletop']);
  assert.ok(container.innerHTML.includes('data-wbc-metric="mean"'));
  assert.ok(container.innerHTML.includes('data-wbc-filter="90"'));
  assert.ok(container.innerHTML.includes('Sort: Descending ↓'));
  assert.ok(container.innerHTML.includes('data-wbc-selected-id="aura-zen"'));

  const fallback = mountDefault({ metric: 'bogus', filter: 'bogus', selectedId: 'missing' });
  assert.equal(fallback.api.getState().metric, 'p99');
  assert.equal(fallback.api.getState().filter, 'all');
  assert.equal(fallback.api.getState().selectedId, 'blood-aura');
  fallback.api.destroy();
});

/* ─────────────────────────────────────────────────────────────────────────────
   8. Mount — interactions
   ───────────────────────────────────────────────────────────────────────────── */

test('setMetric switches pills, chart metric, panel order and primary emphasis', () => {
  const { container, api } = mountDefault();
  assert.equal(api.setMetric('mean'), true);
  assert.equal(api.getState().metric, 'mean');
  assert.ok(container.innerHTML.includes('data-wbc-metric="mean"'));
  assert.ok(container.innerHTML.includes('aria-label="Mean frame time in microseconds'));
  assert.ok(container.innerHTML.includes('5.6 µs'));
  assert.match(container.innerHTML, /data-wbc-action="metric" data-wbc-metric="mean" aria-pressed="true"/);
  assert.match(container.innerHTML, /data-wbc-action="metric" data-wbc-metric="p99" aria-pressed="false"/);
  assert.match(container.innerHTML, /<section class="wbc-panel is-primary" data-wbc-panel="frame"/);

  assert.equal(api.setMetric('gzip'), true);
  assert.equal(api.getState().metric, 'gzip');
  const gzipHtml = container.innerHTML;
  assert.ok(gzipHtml.includes('data-wbc-metric="gzip"'));
  assert.match(gzipHtml, /<section class="wbc-panel is-primary" data-wbc-panel="size"/);
  assert.ok(gzipHtml.indexOf('data-wbc-panel="size"') < gzipHtml.indexOf('data-wbc-panel="frame"'));
  assert.ok(gzipHtml.indexOf('data-wbc-panel="frame"') < gzipHtml.indexOf('data-wbc-panel="headroom"'));

  assert.equal(api.setMetric('headroom'), true);
  const headroomHtml = container.innerHTML;
  assert.equal(api.getState().metric, 'headroom');
  assert.match(headroomHtml, /<section class="wbc-panel is-primary" data-wbc-panel="headroom"/);
  assert.ok(headroomHtml.indexOf('data-wbc-panel="headroom"') < headroomHtml.indexOf('data-wbc-panel="frame"'));
  assert.ok(headroomHtml.indexOf('data-wbc-panel="frame"') < headroomHtml.indexOf('data-wbc-panel="size"'));

  // Aliases are accepted.
  assert.equal(api.setMetric('p99Us'), true);
  assert.equal(api.getState().metric, 'p99');
  assert.throws(() => api.setMetric('throughput'), RangeError);
  assert.equal(api.getState().metric, 'p99');
  api.destroy();
});

test('clicking metric, filter, sort and world controls updates state and markup', () => {
  const { container, api } = mountDefault();

  click(container, { 'data-wbc-action': 'metric', 'data-wbc-metric': 'mean' });
  assert.equal(api.getState().metric, 'mean');

  click(container, { 'data-wbc-action': 'filter', 'data-wbc-filter': '120' });
  assert.equal(api.getState().filter, '120');
  assert.equal(api.getState().visibleCount, 8);
  assert.deepEqual(api.getState().visibleIds, [
    'aura-whiteboard',
    'aura-pulse',
    'aura-solar',
    'aura-beats',
    'aura-studio3d',
    'blood-aura',
    'aura-cyberdeck',
    'aura-synth',
  ]);
  assert.match(container.innerHTML, /data-wbc-action="filter" data-wbc-filter="120" aria-pressed="true"/);

  click(container, { 'data-wbc-action': 'filter', 'data-wbc-filter': 'all' });
  assert.equal(api.getState().filter, 'all');

  click(container, { 'data-wbc-action': 'sort' });
  assert.equal(api.getState().sortAscending, false);
  assert.ok(container.innerHTML.includes('Sort: Descending ↓'));
  assert.equal(api.getState().visibleIds[0], 'aura-cinema');
  click(container, { 'data-wbc-action': 'sort' });
  assert.equal(api.getState().sortAscending, true);
  assert.equal(api.getState().visibleIds[0], 'aura-tabletop');

  click(container, { 'data-world-id': 'aura-zen' });
  assert.equal(api.getState().selectedId, 'aura-zen');
  assert.ok(container.innerHTML.includes('data-wbc-selected-id="aura-zen"'));
  assert.ok(container.innerHTML.includes('Aura Zen Garden'));
  assert.match(container.innerHTML, /<g class="wbc-bar is-highlighted" data-world-id="aura-zen"/);
  api.destroy();
});

test('setFilter validates, narrows to 90Hz, auto-selects a visible world and restores on 120Hz', () => {
  const { container, api } = mountDefault();
  assert.equal(api.setFilter('90'), true);
  const state90 = api.getState();
  assert.equal(state90.filter, '90');
  assert.deepEqual(state90.visibleIds, ['aura-tabletop', 'aura-earth', 'aura-zen', 'aura-cinema']);
  assert.equal(state90.visibleCount, 4);
  assert.equal(state90.selectedId, 'aura-tabletop', 'selected world moves to first visible world');
  assert.ok(container.innerHTML.includes('data-wbc-selected-id="aura-tabletop"'));
  assert.equal((container.innerHTML.match(/class="wbc-bar[ "]/g) || []).length, 4);
  assert.equal((container.innerHTML.match(/class="wbc-size-row[ "]/g) || []).length, 4);
  assert.equal((container.innerHTML.match(/<tr class="wbc-table-row/g) || []).length, 4);

  assert.equal(api.setFilter('120Hz'), true);
  const state120 = api.getState();
  assert.equal(state120.filter, '120');
  assert.equal(state120.visibleCount, 8);
  assert.deepEqual(state120.visibleIds, [
    'aura-whiteboard',
    'aura-pulse',
    'aura-solar',
    'aura-studio3d',
    'aura-beats',
    'blood-aura',
    'aura-cyberdeck',
    'aura-synth',
  ]);
  assert.equal(state120.selectedId, 'aura-whiteboard');
  assert.equal(api.setFilter('all'), true);
  assert.equal(api.getState().visibleCount, 12);
  assert.throws(() => api.setFilter('144Hz'), RangeError);
  assert.equal(api.getState().filter, 'all');
  api.destroy();
});

test('selectWorld validates ids and hovers update the detail card without changing selection', () => {
  const { container, api } = mountDefault();
  assert.equal(api.selectWorld('aura-cinema'), true);
  assert.equal(api.getState().selectedId, 'aura-cinema');
  assert.ok(container.innerHTML.includes('data-wbc-selected-id="aura-cinema"'));
  assert.equal(api.selectWorld('missing-world'), false);
  assert.equal(api.selectWorld(null), false);
  assert.equal(api.selectWorld(42), false);
  assert.equal(api.getState().selectedId, 'aura-cinema');

  hover(container, { 'data-world-id': 'aura-solar' });
  assert.equal(api.getState().hoveredId, 'aura-solar');
  assert.equal(api.getState().selectedId, 'aura-cinema');
  assert.ok(container._detail.innerHTML.includes('Aura Solar Orrery'));
  assert.ok(container._detail.innerHTML.includes('10.9 µs'));
  assert.ok(container._detail.innerHTML.includes('data-wbc-selected-id="aura-solar"'));

  focusIn(container, { 'data-world-id': 'aura-zen' });
  assert.equal(api.getState().hoveredId, 'aura-zen');
  assert.ok(container._detail.innerHTML.includes('Aura Zen Garden'));

  container._dispatch('mouseleave', {});
  assert.equal(api.getState().hoveredId, null);
  assert.ok(container._detail.innerHTML.includes('Aura Cinema'), 'detail reverts to selected world');
  assert.ok(container._detail.innerHTML.includes('data-wbc-selected-id="aura-cinema"'));
  api.destroy();
});

test('live timing probe button updates charts, table, detail and state; callback fires', async () => {
  const probeCalls = [];
  const { container, api } = mountDefault({
    probe: { samples: 6, now: makeStepClock(0.128), fetch: readWorld },
    onProbe(results, state) {
      probeCalls.push({ results, state });
    },
  });

  click(container, { 'data-wbc-action': 'probe' });
  await api.runProbe();
  assert.equal(probeCalls.length, 1);
  assert.equal(probeCalls[0].results.length, 12);
  assert.equal(probeCalls[0].state.probeRuns, 1);
  assert.equal(probeCalls[0].state.live['blood-aura'].meanUs, 4);

  const state = api.getState();
  assert.equal(state.probeRuns, 1);
  assert.equal(state.lastProbe.runs, 1);
  assert.equal(state.lastProbe.worlds, 12);
  assert.equal(state.lastProbe.measured, 12);
  assert.ok(state.live);
  assert.equal(Object.keys(state.live).length, 12);
  assert.equal(state.live['blood-aura'].meanUs, 4);
  assert.equal(state.live['blood-aura'].p99Us, 4);
  assert.equal(state.summary.zeroLeakLabel, '12/12');
  assert.equal(state.summary.totalRawBytes, 2049775);

  const html = container.innerHTML;
  assert.ok(html.includes('data-wbc-live="true"'));
  assert.ok(html.includes('Live probe'));
  assert.ok(html.includes('4.0 µs'));
  assert.ok(!html.includes('22.5 µs'), 'baseline p99 chart values replaced by live probe values');
  assert.ok(html.includes('baseline p99 14.9 µs'));
  assert.ok(html.includes('Probe #1 · 12/12 worlds timed live'));
  assert.match(html, /class="wbc-panel is-primary" data-wbc-panel="frame"/);
  assert.ok(html.includes('wbc-live-badge'));

  // Probe again increments run counter and uses fresh samples.
  click(container, { 'data-wbc-action': 'probe' });
  await api.runProbe();
  assert.equal(api.getState().probeRuns, 2);
  assert.equal(probeCalls.length, 2);
  assert.ok(container.innerHTML.includes('Probe #2 · 12/12 worlds timed live'));

  // Live results are snapshots, not shared mutable references.
  const liveSnapshot = api.getState().live;
  liveSnapshot['blood-aura'].meanUs = 999;
  assert.equal(api.getState().live['blood-aura'].meanUs, 4);

  // Baseline dataset remains untouched.
  assert.equal(BENCHMARK_BY_ID['blood-aura'].p99Us, 14.9);
  assert.equal(BENCHMARK_BY_ID['blood-aura'].meanUs, 8.8);
  api.destroy();
});

test('probe keeps the baseline when timing fails and supports retry', async () => {
  let stalled = true;
  const tick = makeStepClock(0.128);
  const { container, api } = mountDefault({
    probe: { samples: 5, fetch: readWorld, now: () => stalled ? 10 : tick() },
  });
  assert.deepEqual(await api.runProbe(), []);
  assert.equal(api.getState().probeRuns, 0);
  assert.equal(api.getState().live, null);
  assert.equal(api.getState().probing, false);
  assert.match(container.innerHTML, /clock/i);
  stalled = false;
  assert.equal((await api.runProbe()).length, 12);
  assert.equal(api.getState().probeRuns, 1);
  click(container, { 'data-wbc-action': 'baseline' });
  assert.equal(api.getState().live, null);
  assert.equal(api.getState().summary.totalRawBytes, manifest.totalRawBytes);
  assert.ok(container.innerHTML.includes('data-wbc-live="false"'));
  api.destroy();
});

test('destroy aborts a pending download, and repeated probes share one job', async () => {
  let start;
  const started = new Promise(resolve => { start = resolve; });
  const fetch = (_url, { signal }) => new Promise((resolve, reject) => {
    signal.addEventListener('abort', () => reject(signal.reason), { once: true });
    start(signal);
  });
  const { container, api } = mountDefault({ probe: { fetch } });
  const job = api.runProbe();
  assert.equal(api.runProbe(), job);
  const signal = await started;
  assert.equal(api.getState().probing, true);
  api.destroy();
  assert.equal(signal.aborted, true);
  assert.deepEqual(await job, []);
  assert.equal(container.innerHTML, '');
  assert.equal(api.getState().live, null);
});

test('destroy removes listeners, clears markup and makes mutating methods no-ops', async () => {
  const { container, api } = mountDefault();
  assert.equal(container._listenerCount(), 5);
  assert.ok(container.innerHTML.length > 1000);

  api.destroy();
  assert.equal(container._listenerCount(), 0);
  assert.equal(container.innerHTML, '');
  assert.equal(api.getState().destroyed, true);
  assert.deepEqual(api.getState().visibleIds, []);

  // Idempotent and safe post-destroy.
  api.destroy();
  assert.equal(container._listenerCount(), 0);
  assert.equal(api.setMetric('mean'), false);
  assert.equal(api.setFilter('90'), false);
  assert.equal(api.selectWorld('blood-aura'), false);
  assert.deepEqual(await api.runProbe(), []);
  assert.equal(api.getState().metric, 'p99');
  assert.equal(container.innerHTML, '');
});

test('custom entries with hostile strings are escaped and rendered safely on mount', () => {
  const entries = [
    {
      id: 'evil"><script>',
      name: '<img src=x onerror=alert(1)>',
      shortLabel: 'Evil & Co',
      targetHz: 120,
      meanUs: 2,
      p99Us: 4,
      rawBytes: 1024,
      gzipKb: 1,
      pageGrowth: 0,
    },
    {
      id: 'safe-90',
      name: 'Safe 90',
      shortLabel: 'Safe 90',
      targetHz: 90,
      meanUs: 3,
      p99Us: 5,
      rawBytes: 2048,
      gzipKb: 2,
      pageGrowth: 0,
    },
  ];
  const { container, api } = mountDefault({ entries, selectedId: 'safe-90' });
  const html = container.innerHTML;
  assert.ok(!html.includes('<img src=x'));
  assert.ok(!html.includes('<script>alert'));
  assert.ok(html.includes('&lt;img src=x onerror=alert(1)&gt;'));
  assert.equal(api.getState().totalCount, 2);
  assert.equal(api.getState().selectedId, 'safe-90');
  assert.equal(api.setFilter('90'), true);
  assert.deepEqual(api.getState().visibleIds, ['safe-90']);
  assert.equal(api.setFilter('120'), true);
  assert.deepEqual(api.getState().visibleIds, ['evil"><script>']);
  api.destroy();
});

test('timing bars use the measured range without flattening fast worlds or inventing height at zero', () => {
  const svg = buildFrameTimeBarSvg([0, 8, 16].map((p99Us, i) => ({ ...WASM_BENCHMARK_DATASET[i], p99Us })));
  const heights = [...svg.matchAll(/class="wbc-bar-fill"[^>]* height="([^"]+)"/g)].map(m => Number(m[1]));
  assert.equal(heights[0], 0);
  assert.ok(heights[1] > 75);
  assert.ok(Math.abs(heights[2] - heights[1] * 2) <= 0.02);
  const slow = buildFrameTimeBarSvg([{ ...WASM_BENCHMARK_DATASET[0], p99Us: 12500 }]);
  assert.ok(!slow.includes('Every world sits well below'));
});

test('the table and detail badge use the CLI half-budget gate and reject page growth', () => {
  const first = WASM_BENCHMARK_DATASET[0];
  for (const [p99Us, pageGrowth, expected] of [[100, 0, 'PASS'], [4200, 0, 'WATCH'], [60, 1, 'WATCH']]) {
    const entries = [{ ...first, p99Us, pageGrowth }];
    assert.equal(computeBudgetHeadroomRows(entries)[0].passed, expected === 'PASS');
    assert.ok(buildBudgetHeadroomTable(entries).includes(`</span>${expected}</td>`));
    const { container, api } = mountDefault({ entries });
    assert.ok(container.innerHTML.includes(`class="wbc-verdict">${expected}`));
    api.destroy();
  }
});

test('narrow mounts use labelled touch targets and switch back to the charts on resize', () => {
  const doc = createFakeDocument();
  let notify, released = false;
  doc.defaultView = { ResizeObserver: class {
    constructor(fn) { notify = fn; }
    observe() {}
    disconnect() { released = true; }
  } };
  const container = createFakeContainer(doc);
  container.clientWidth = 338;
  const api = mountWasmBenchCharts(container);
  assert.equal((container.innerHTML.match(/class="wbc-compact-row"/g) || []).length, 24);
  assert.ok(!container.innerHTML.includes('wbc-frame-svg'));
  click(container, { 'data-world-id': 'aura-zen' });
  assert.equal(api.getState().selectedId, 'aura-zen');
  notify([{ contentRect: { width: 915 } }]);
  assert.ok(container.innerHTML.includes('wbc-frame-svg'));
  assert.equal(api.getState().selectedId, 'aura-zen');
  api.destroy();
  assert.equal(released, true);
});

test('keyboard activation selects focused SVG bars and ignores unrelated keys', () => {
  const { container, api } = mountDefault();
  let prevented = 0;
  for (const [key, id] of [['Enter', 'aura-zen'], [' ', 'aura-solar'], ['ArrowDown', 'aura-cinema']]) {
    const target = makeTarget({ 'data-world-id': id, role: 'button' });
    container._dispatch('keydown', { target, key, preventDefault: () => prevented++ });
    if (key !== 'ArrowDown') assert.equal(api.getState().selectedId, id);
  }
  assert.equal(api.getState().selectedId, 'aura-solar');
  assert.equal(prevented, 2);
  api.destroy();
});
