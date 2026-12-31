// Blood Aura — Compiled Blood 0.0.28 WASM XR Benchmark Charts.
//
// Zero-dependency ES module powering interactive SVG/HTML benchmark
// visualizations for all 12 real compiled Blood XR worlds in `site/xr/`.
// Pure data + calculators + SVG builders are 100% testable in Node without a
// DOM; `mountWasmBenchCharts(containerEl)` is the opt-in browser mount.
//
// Medians of seven runs of `node tools/bench-all-xr.mjs --frames 3000 --json`
// on Linux x86-64, Node 26.10.0, after 120 warmup frames per run.
//   • target refresh 120 Hz (8,333.33 µs) or 90 Hz (11,111.11 µs)
//   • p99 frame time gate ≤ 50% of frame budget
//   • zero WASM memory page growth after warmup (leak regression gate)
//   • raw + gzip payload footprint of each compiled `.wasm`

/* ─────────────────────────────────────────────────────────────────────────────
   1. Frozen dataset — verified baseline from tools/bench-all-xr.mjs
   ───────────────────────────────────────────────────────────────────────────── */

export const FRAME_BUDGET_US = Object.freeze({
  120: 8333.33,
  90: 11111.11,
});

export const P99_BUDGET_LIMIT_RATIO = 0.5;

export const WASM_BENCHMARK_DATASET = Object.freeze(
  [
    {
      id: 'blood-aura',
      name: 'Blood Aura Stage',
      shortLabel: 'Blood Aura',
      targetHz: 120,
      meanUs: 8.8,
      p99Us: 14.9,
      rawBytes: 259882,
      gzipKb: 98.984,
      pageGrowth: 0,
    },
    {
      id: 'aura-pulse',
      name: 'Aura Pulse',
      shortLabel: 'Aura Pulse',
      targetHz: 120,
      meanUs: 6.3,
      p99Us: 10.0,
      rawBytes: 148581,
      gzipKb: 57.938,
      pageGrowth: 0,
    },
    {
      id: 'aura-cinema',
      name: 'Aura Cinema',
      shortLabel: 'Aura Cinema',
      targetHz: 90,
      meanUs: 13.8,
      p99Us: 22.5,
      rawBytes: 246246,
      gzipKb: 93.99,
      pageGrowth: 0,
    },
    {
      id: 'aura-zen',
      name: 'Aura Zen Garden',
      shortLabel: 'Zen Garden',
      targetHz: 90,
      meanUs: 11.8,
      p99Us: 17.2,
      rawBytes: 167094,
      gzipKb: 66.984,
      pageGrowth: 0,
    },
    {
      id: 'aura-solar',
      name: 'Aura Solar Orrery',
      shortLabel: 'Solar Orrery',
      targetHz: 120,
      meanUs: 6.7,
      p99Us: 10.9,
      rawBytes: 138767,
      gzipKb: 55.457,
      pageGrowth: 0,
    },
    {
      id: 'aura-beats',
      name: 'Aura Beat Grid',
      shortLabel: 'Beat Grid',
      targetHz: 120,
      meanUs: 7.2,
      p99Us: 13.6,
      rawBytes: 146946,
      gzipKb: 57.628,
      pageGrowth: 0,
    },
    {
      id: 'aura-whiteboard',
      name: 'Aura Whiteboard 3D',
      shortLabel: 'Whiteboard',
      targetHz: 120,
      meanUs: 5.8,
      p99Us: 9.7,
      rawBytes: 145468,
      gzipKb: 56.925,
      pageGrowth: 0,
    },
    {
      id: 'aura-tabletop',
      name: 'Aura Tabletop Chess',
      shortLabel: 'Tabletop',
      targetHz: 90,
      meanUs: 5.6,
      p99Us: 9.3,
      rawBytes: 143847,
      gzipKb: 58.456,
      pageGrowth: 0,
    },
    {
      id: 'aura-cyberdeck',
      name: 'Aura Cyber Deck',
      shortLabel: 'Cyber Deck',
      targetHz: 120,
      meanUs: 9.3,
      p99Us: 16.1,
      rawBytes: 177303,
      gzipKb: 66.224,
      pageGrowth: 0,
    },
    {
      id: 'aura-earth',
      name: 'Aura Earth',
      shortLabel: 'Earth',
      targetHz: 90,
      meanUs: 7.1,
      p99Us: 11.6,
      rawBytes: 167570,
      gzipKb: 64.35,
      pageGrowth: 0,
    },
    {
      id: 'aura-synth',
      name: 'Aura Synth',
      shortLabel: 'Synth',
      targetHz: 120,
      meanUs: 12.6,
      p99Us: 20.4,
      rawBytes: 150623,
      gzipKb: 59.226,
      pageGrowth: 0,
    },
    {
      id: 'aura-studio3d',
      name: 'Aura Studio 3D',
      shortLabel: 'Studio 3D',
      targetHz: 120,
      meanUs: 7.3,
      p99Us: 12.4,
      rawBytes: 157448,
      gzipKb: 62.393,
      pageGrowth: 0,
    },
  ].map((entry) =>
    Object.freeze({
      ...entry,
      frameBudgetUs: FRAME_BUDGET_US[entry.targetHz],
      budgetUs: FRAME_BUDGET_US[entry.targetHz],
      gzipBytes: Math.round(entry.gzipKb * 1000),
      pageGrowthPages: entry.pageGrowth,
      workload: 'moving 6DoF head + dual 26-joint tracked hands',
      engine: 'Blood XR 0.0.28',
    }),
  ),
);

export const BENCHMARK_BY_ID = Object.freeze(
  Object.fromEntries(WASM_BENCHMARK_DATASET.map((entry) => [entry.id, entry])),
);

export const BENCH_METRICS = Object.freeze([
  Object.freeze({
    id: 'p99',
    label: 'p99 Frame Time',
    chartMetric: 'p99Us',
    sortKey: 'p99Us',
    frameMetric: 'p99Us',
  }),
  Object.freeze({
    id: 'mean',
    label: 'Mean Frame Time',
    chartMetric: 'meanUs',
    sortKey: 'meanUs',
    frameMetric: 'meanUs',
  }),
  Object.freeze({
    id: 'gzip',
    label: 'Gzip Footprint',
    chartMetric: 'gzipKb',
    sortKey: 'gzipKb',
    frameMetric: 'p99Us',
  }),
  Object.freeze({
    id: 'headroom',
    label: '120Hz Headroom',
    chartMetric: 'headroom',
    sortKey: 'headroom',
    frameMetric: 'p99Us',
  }),
]);

export const BENCH_FILTERS = Object.freeze([
  Object.freeze({ id: 'all', label: `All ${WASM_BENCHMARK_DATASET.length}`, targetHz: null }),
  Object.freeze({ id: '120', label: '120Hz', targetHz: 120 }),
  Object.freeze({ id: '90', label: '90Hz', targetHz: 90 }),
]);

const METRIC_BY_ID = Object.freeze(Object.fromEntries(BENCH_METRICS.map((m) => [m.id, m])));
const FILTER_BY_ID = Object.freeze(Object.fromEntries(BENCH_FILTERS.map((f) => [f.id, f])));

/* ─────────────────────────────────────────────────────────────────────────────
   2. Small shared helpers
   ───────────────────────────────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

function roundTo(value, digits = 2) {
  if (!Number.isFinite(value)) return 0;
  const factor = 10 ** digits;
  // The average of decimal samples can land one ULP below a rounding boundary.
  return Math.round((value + Number.EPSILON * Math.abs(value)) * factor) / factor;
}

export function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => {
    switch (ch) {
      case '&':
        return '&amp;';
      case '<':
        return '&lt;';
      case '>':
        return '&gt;';
      case '"':
        return '&quot;';
      case "'":
        return '&#39;';
      default:
        return ch;
    }
  });
}

export const escapeXml = escapeHtml;

export function formatInt(value) {
  const n = Number(value);
  if (!Number.isFinite(n)) return '0';
  return String(Math.round(n)).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
}

export function formatMicros(value, digits = 1) {
  const n = Number(value);
  if (!Number.isFinite(n)) return '—';
  return `${n.toFixed(digits)} µs`;
}

export function formatKb(value, digits = 1) {
  const n = Number(value);
  if (!Number.isFinite(n)) return '—';
  return `${n.toFixed(digits)} KB`;
}

export function formatPct(value, digits = 2) {
  const n = Number(value);
  if (!Number.isFinite(n)) return '—';
  return `${n.toFixed(digits)}%`;
}

function formatBudgetUs(us) {
  return `${formatInt(Math.round(us))} µs`;
}

function sanitizeIdPrefix(prefix) {
  const safe = String(prefix ?? 'wbc').replace(/[^a-zA-Z0-9_-]/g, '-');
  return safe || 'wbc';
}

export function getBudgetUs(entry) {
  if (!entry || typeof entry !== 'object') return 0;
  const direct = Number(entry.frameBudgetUs ?? entry.budgetUs);
  if (Number.isFinite(direct) && direct > 0) return direct;
  const fromHz = FRAME_BUDGET_US[Number(entry.targetHz)];
  if (Number.isFinite(fromHz) && fromHz > 0) return fromHz;
  const hz = Number(entry.targetHz);
  return hz > 0 ? 1_000_000 / hz : 0;
}

export function getGzipBytes(entry) {
  if (!entry || typeof entry !== 'object') return 0;
  if (Number.isFinite(Number(entry.gzipBytes))) return Number(entry.gzipBytes);
  if (Number.isFinite(Number(entry.gzipKb))) return Math.round(Number(entry.gzipKb) * 1000);
  return 0;
}

export function getPageGrowth(entry) {
  if (!entry || typeof entry !== 'object') return 0;
  if (Number.isFinite(Number(entry.pageGrowth))) return Number(entry.pageGrowth);
  if (Number.isFinite(Number(entry.pageGrowthPages))) return Number(entry.pageGrowthPages);
  return 0;
}

export function getHeadroomRatio(entry) {
  const p99 = Number(entry?.p99Us);
  const budget = getBudgetUs(entry);
  if (!Number.isFinite(p99) || p99 <= 0 || budget <= 0) return 0;
  return budget / p99;
}

export function normalizeMetricId(metric) {
  if (metric === undefined || metric === null || metric === '') return 'p99';
  const key = String(metric).trim().toLowerCase().replace(/[\s_]+/g, '');
  if (METRIC_BY_ID[key]) return key;
  if (key === 'p99us' || key === 'p99-frametime' || key === 'p99frametime' || key === 'frametime') return 'p99';
  if (key === 'meanus' || key === 'mean-frametime' || key === 'meanframetime') return 'mean';
  if (key === 'gzipkb' || key === 'gzip-footprint' || key === 'gzipfootprint' || key === 'size') return 'gzip';
  if (key === '120hz-headroom' || key === '120hzheadroom' || key === 'headroom-ratio' || key === 'headroomratio') {
    return 'headroom';
  }
  return null;
}

export function normalizeFilterId(filter) {
  if (
    filter === undefined ||
    filter === null ||
    filter === '' ||
    filter === 'all' ||
    filter === 'All 9' ||
    filter === 'All 12'
  ) {
    return 'all';
  }
  const key = String(filter).trim().toLowerCase().replace(/\s+/g, '');
  if (key === 'all' || key === 'all9' || key === 'all12') return 'all';
  if (key === '90' || key === '90hz') return '90';
  if (key === '120' || key === '120hz') return '120';
  return null;
}

/* ─────────────────────────────────────────────────────────────────────────────
   3. Fleet summary, sorting, filtering, headroom math
   ───────────────────────────────────────────────────────────────────────────── */

export function computeFleetSummary(entries = WASM_BENCHMARK_DATASET) {
  const list = Array.isArray(entries) ? entries.filter((entry) => entry && typeof entry === 'object') : [];
  const count = list.length;

  let totalRawBytes = 0;
  let totalGzipKbRaw = 0;
  let totalGzipBytes = 0;
  let zeroLeakCount = 0;
  let totalGrowthPagesRaw = 0;
  let sumMeanUs = 0;
  let sumP99Us = 0;
  let maxBudgetPct = 0;

  let fastestWorld = null;
  let highestP99 = null;
  let maxHeadroomWorld = null;
  let minHeadroomWorld = null;

  for (const entry of list) {
    const meanUs = Number(entry.meanUs) || 0;
    const p99Us = Number(entry.p99Us) || 0;
    const rawBytes = Number(entry.rawBytes ?? entry.bytes) || 0;
    const gzipKb = Number(entry.gzipKb) || 0;
    const gzipBytes = getGzipBytes(entry);
    const growth = getPageGrowth(entry);
    const budgetUs = getBudgetUs(entry);
    const headroom = getHeadroomRatio(entry);
    const budgetPct = budgetUs > 0 ? (p99Us / budgetUs) * 100 : 0;

    totalRawBytes += rawBytes;
    totalGzipKbRaw += gzipKb;
    totalGzipBytes += gzipBytes;
    sumMeanUs += meanUs;
    sumP99Us += p99Us;
    totalGrowthPagesRaw += Math.max(0, growth);
    maxBudgetPct = Math.max(maxBudgetPct, budgetPct);
    if (growth === 0) zeroLeakCount += 1;

    if (
      fastestWorld === null ||
      meanUs < Number(fastestWorld.meanUs) ||
      (meanUs === Number(fastestWorld.meanUs) && String(entry.id) < String(fastestWorld.id))
    ) {
      fastestWorld = entry;
    }

    if (
      highestP99 === null ||
      p99Us > Number(highestP99.p99Us) ||
      (p99Us === Number(highestP99.p99Us) && String(entry.id) < String(highestP99.id))
    ) {
      highestP99 = entry;
    }

    if (
      maxHeadroomWorld === null ||
      headroom > Number(maxHeadroomWorld.headroomRatio) ||
      (headroom === Number(maxHeadroomWorld.headroomRatio) && String(entry.id) < String(maxHeadroomWorld.id))
    ) {
      maxHeadroomWorld = {
        id: entry.id,
        name: entry.name,
        headroomRatio: headroom,
        targetHz: Number(entry.targetHz) || 0,
      };
    }

    if (
      minHeadroomWorld === null ||
      headroom < Number(minHeadroomWorld.headroomRatio) ||
      (headroom === Number(minHeadroomWorld.headroomRatio) && String(entry.id) < String(minHeadroomWorld.id))
    ) {
      minHeadroomWorld = {
        id: entry.id,
        name: entry.name,
        headroomRatio: headroom,
        targetHz: Number(entry.targetHz) || 0,
      };
    }
  }

  const fastestSnapshot = fastestWorld
    ? {
        id: fastestWorld.id,
        name: fastestWorld.name,
        meanUs: Number(fastestWorld.meanUs) || 0,
        p99Us: Number(fastestWorld.p99Us) || 0,
        targetHz: Number(fastestWorld.targetHz) || 0,
      }
    : null;

  const highestP99Snapshot = highestP99
    ? {
        id: highestP99.id,
        name: highestP99.name,
        meanUs: Number(highestP99.meanUs) || 0,
        p99Us: Number(highestP99.p99Us) || 0,
        targetHz: Number(highestP99.targetHz) || 0,
      }
    : null;

  const maxHeadroomSnapshot = maxHeadroomWorld
    ? {
        id: maxHeadroomWorld.id,
        name: maxHeadroomWorld.name,
        ratio: roundTo(maxHeadroomWorld.headroomRatio, 2),
        headroomRatio: roundTo(maxHeadroomWorld.headroomRatio, 2),
        targetHz: maxHeadroomWorld.targetHz,
      }
    : null;

  const minHeadroomSnapshot = minHeadroomWorld
    ? {
        id: minHeadroomWorld.id,
        name: minHeadroomWorld.name,
        ratio: roundTo(minHeadroomWorld.headroomRatio, 2),
        headroomRatio: roundTo(minHeadroomWorld.headroomRatio, 2),
        targetHz: minHeadroomWorld.targetHz,
      }
    : null;

  const totalGzipKb = roundTo(totalGzipKbRaw, 1);

  return {
    count,
    totalRawBytes,
    totalRawMb: roundTo(totalRawBytes / 1_000_000, 2),
    totalGzipKb,
    totalGzipKB: totalGzipKb,
    totalGzipBytes,
    fastestWorld: fastestSnapshot,
    fastestId: fastestSnapshot?.id ?? null,
    fastestName: fastestSnapshot?.name ?? null,
    highestP99: highestP99Snapshot,
    highestP99Id: highestP99Snapshot?.id ?? null,
    highestP99Name: highestP99Snapshot?.name ?? null,
    maxHeadroomRatio: maxHeadroomSnapshot?.ratio ?? 0,
    maxHeadroomWorld: maxHeadroomSnapshot,
    maxHeadroomId: maxHeadroomSnapshot?.id ?? null,
    minHeadroomRatio: minHeadroomSnapshot?.ratio ?? 0,
    minHeadroomWorld: minHeadroomSnapshot,
    averageMeanUs: count ? roundTo(sumMeanUs / count, 2) : 0,
    averageP99Us: count ? roundTo(sumP99Us / count, 2) : 0,
    maxP99BudgetPct: roundTo(maxBudgetPct, 4),
    totalGrowthPages: totalGrowthPagesRaw,
    zeroLeakCount,
    zeroLeakLabel: `${zeroLeakCount}/${count}`,
    allZeroLeak: count > 0 && zeroLeakCount === count,
    allWithinBudget: count > 0 && list.every((entry) => Number(entry.p99Us) <= getBudgetUs(entry)),
  };
}

const SORT_GETTERS = Object.freeze({
  p99Us: (entry) => Number(entry.p99Us) || 0,
  meanUs: (entry) => Number(entry.meanUs) || 0,
  gzipKb: (entry) => Number(entry.gzipKb) || 0,
  headroom: (entry) => getHeadroomRatio(entry),
  targetHz: (entry) => Number(entry.targetHz) || 0,
});

export function sortBenchmarkEntries(entries = WASM_BENCHMARK_DATASET, metric = 'p99Us', direction = 'asc') {
  const getter = SORT_GETTERS[metric];
  if (!getter) {
    throw new RangeError(`Unknown benchmark sort metric: ${metric}`);
  }

  let factor = 1;
  if (direction === 'desc' || direction === 'descending' || direction === -1) {
    factor = -1;
  } else if (
    direction === undefined ||
    direction === null ||
    direction === 'asc' ||
    direction === 'ascending' ||
    direction === 1
  ) {
    factor = 1;
  } else {
    throw new RangeError(`Unknown benchmark sort direction: ${direction}`);
  }

  const list = Array.isArray(entries) ? entries.filter((entry) => entry && typeof entry === 'object') : [];
  return [...list].sort((a, b) => {
    const va = getter(a);
    const vb = getter(b);
    if (va !== vb) return (va - vb) * factor;
    return String(a.id ?? '').localeCompare(String(b.id ?? ''));
  });
}

export function filterBenchmarkEntries(entries = WASM_BENCHMARK_DATASET, filter = 'all') {
  const normalized = normalizeFilterId(filter);
  if (!normalized) {
    throw new RangeError(`Unknown benchmark filter: ${filter}`);
  }
  const list = Array.isArray(entries) ? entries.filter((entry) => entry && typeof entry === 'object') : [];
  if (normalized === 'all') return [...list];
  const targetHz = Number(normalized);
  return list.filter((entry) => Number(entry.targetHz) === targetHz);
}

function passesGate(entry) {
  const budget = getBudgetUs(entry);
  return budget > 0 && entry.p99Us <= budget * P99_BUDGET_LIMIT_RATIO
    && entry.meanUs <= budget && getPageGrowth(entry) === 0;
}

export function computeBudgetHeadroomRows(entries = WASM_BENCHMARK_DATASET) {
  const list = Array.isArray(entries) ? entries.filter((entry) => entry && typeof entry === 'object') : [];
  return list.map((entry) => {
    const budgetUs = getBudgetUs(entry);
    const p99Us = Number(entry.p99Us) || 0;
    const meanUs = Number(entry.meanUs) || 0;
    const targetHz = Number(entry.targetHz) || 0;
    const p99BudgetPct = budgetUs > 0 ? (p99Us / budgetUs) * 100 : 0;
    const meanBudgetPct = budgetUs > 0 ? (meanUs / budgetUs) * 100 : 0;
    const headroomRatio = getHeadroomRatio(entry);
    return {
      id: entry.id,
      name: entry.name,
      targetHz,
      frameBudgetUs: budgetUs,
      budgetLabel: formatBudgetUs(budgetUs),
      p99Us,
      meanUs,
      p99BudgetPct: roundTo(p99BudgetPct, 4),
      meanBudgetPct: roundTo(meanBudgetPct, 4),
      p99BudgetPctLabel: formatPct(p99BudgetPct, 2),
      meanBudgetPctLabel: formatPct(meanBudgetPct, 2),
      headroomRatio: roundTo(headroomRatio, 2),
      headroomLabel: `${headroomRatio.toFixed(1)}×`,
      passed: passesGate(entry),
      underPointThreePercent: p99BudgetPct < 0.3,
      zeroLeak: getPageGrowth(entry) === 0,
    };
  });
}

export function buildBudgetHeadroomTable(entries = WASM_BENCHMARK_DATASET, options = {}) {
  const list = Array.isArray(entries) ? entries.filter((entry) => entry && typeof entry === 'object') : [];
  const rows = computeBudgetHeadroomRows(list);
  const highlightId = options && typeof options === 'object' ? options.highlightId : null;
  const count = rows.length;

  const bodyRows = rows.length
    ? rows
        .map((row) => {
          const highlighted = highlightId && highlightId === row.id;
          return `<tr class="wbc-table-row${highlighted ? ' is-highlighted' : ''}" data-world-id="${escapeHtml(row.id)}" data-target-hz="${escapeHtml(row.targetHz)}" data-p99-budget-pct="${escapeHtml(row.p99BudgetPct)}" data-mean-budget-pct="${escapeHtml(row.meanBudgetPct)}">
            <th scope="row" class="wbc-table-name-cell"><button type="button" class="wbc-table-name" aria-pressed="${Boolean(highlighted)}">${escapeHtml(row.name)}</button><code class="wbc-table-id">${escapeHtml(row.id)}</code></th>
            <td><span class="wbc-hz-badge wbc-hz-${escapeHtml(row.targetHz)}">${escapeHtml(row.targetHz)} Hz</span></td>
            <td class="wbc-num">${escapeHtml(row.budgetLabel)}</td>
            <td class="wbc-num wbc-p99-cell">${escapeHtml(formatMicros(row.p99Us))}</td>
            <td class="wbc-num">${escapeHtml(formatMicros(row.meanUs))}</td>
            <td class="wbc-num wbc-pct-cell"><strong>${escapeHtml(row.p99BudgetPctLabel)}</strong><span class="wbc-pct-sub">of budget</span></td>
            <td class="wbc-num"><span class="wbc-headroom-pill">${escapeHtml(row.headroomLabel)}</span></td>
            <td class="wbc-table-verdict"><span class="wbc-verdict-dot${row.passed ? '' : ' is-warn'}" aria-hidden="true"></span>${row.passed ? 'PASS' : 'WATCH'}</td>
          </tr>`;
        })
        .join('')
    : `<tr class="wbc-table-empty"><td colspan="8">No benchmark worlds match this filter.</td></tr>`;

  const allRows = computeBudgetHeadroomRows(list);
  const allUnderPointThree = allRows.length > 0 && allRows.every((row) => row.underPointThreePercent);
  const zeroLeakCount = allRows.filter((row) => row.zeroLeak).length;
  const caption =
    count > 0
      ? allUnderPointThree
        ? `Frame budget utilization for ${count} compiled Blood XR world${count === 1 ? '' : 's'} — every world uses under 0.3% of its 120 Hz / 90 Hz frame budget at p99.`
        : `Frame budget utilization for ${count} compiled Blood XR world${count === 1 ? '' : 's'} — measured p99 frame time as a share of the 120 Hz / 90 Hz budget.`
      : 'Frame budget utilization — no worlds to display.';

  return `<table class="wbc-table" role="table" aria-label="Refresh budget headroom and frame time utilization">
    <caption class="wbc-table-caption">${escapeHtml(caption)}</caption>
    <thead>
      <tr>
        <th scope="col">World</th>
        <th scope="col">Target</th>
        <th scope="col" class="wbc-num">Budget</th>
        <th scope="col" class="wbc-num">p99</th>
        <th scope="col" class="wbc-num">Mean</th>
        <th scope="col" class="wbc-num">p99 % of budget</th>
        <th scope="col" class="wbc-num">Headroom</th>
        <th scope="col">Gate</th>
      </tr>
    </thead>
    <tbody>${bodyRows}</tbody>
  </table>
  <p class="wbc-table-note">${
    count > 0
      ? allUnderPointThree
        ? `All ${count} worlds use under 0.3% of their frame budget at p99 — ${zeroLeakCount}/${count} with no page growth.`
        : `Worst p99 share in this view: ${escapeHtml(formatPct(Math.max(...rows.map((row) => row.p99BudgetPct))))} of its frame budget · ${zeroLeakCount}/${count} with no page growth.`
      : 'Adjust the filter to display budget utilization.'
  }</p>`;
}

/* ─────────────────────────────────────────────────────────────────────────────
   4. Accessible SVG builders
   ───────────────────────────────────────────────────────────────────────────── */

function widthHeight(options, defaultW, defaultH) {
  const w = Number(options?.width);
  const h = Number(options?.height);
  const width = Number.isFinite(w) && w >= 240 ? Math.round(w) : defaultW;
  const height = Number.isFinite(h) && h >= 160 ? Math.round(h) : defaultH;
  return { width, height };
}

function shortLabelFor(entry) {
  const raw = String(entry.shortLabel ?? entry.name ?? entry.id ?? 'World');
  return raw.length > 14 ? `${raw.slice(0, 13)}…` : raw;
}

export function buildFrameTimeBarSvg(entries = WASM_BENCHMARK_DATASET, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const list = Array.isArray(entries) ? entries.filter((entry) => entry && typeof entry === 'object') : [];
  const metricInput = String(opts.metric ?? 'p99Us').toLowerCase();
  const metric = metricInput === 'mean' || metricInput === 'meanus' ? 'meanUs' : 'p99Us';
  const metricLabel = metric === 'meanUs' ? 'Mean frame time' : 'p99 frame time';
  const metricShort = metric === 'meanUs' ? 'mean' : 'p99';
  const highlightId = opts.highlightId ? String(opts.highlightId) : null;
  const prefix = sanitizeIdPrefix(opts.idPrefix);
  const { width, height } = widthHeight(opts, 920, 420);

  const budget120 = FRAME_BUDGET_US[120];
  const budget90 = FRAME_BUDGET_US[90];
  const ariaLabel = list.length
    ? `${metricLabel} in microseconds for ${list.length} Blood Aura WASM XR world${list.length === 1 ? '' : 's'} against 120 Hz (${formatBudgetUs(budget120)}) and 90 Hz (${formatBudgetUs(budget90)}) frame budgets`
    : `No benchmark worlds to chart for ${metricLabel}`;

  const defs = `<defs>
      <linearGradient id="${prefix}-frame-crimson" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stop-color="#ff5a6e"/>
        <stop offset="52%" stop-color="#dc2626"/>
        <stop offset="100%" stop-color="#7f1d1d"/>
      </linearGradient>
      <linearGradient id="${prefix}-frame-cyan" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stop-color="#bae6fd"/>
        <stop offset="48%" stop-color="#38bdf8"/>
        <stop offset="100%" stop-color="#0369a1"/>
      </linearGradient>
    </defs>`;

  const accent = metric === 'meanUs' ? '#7dd3fc' : '#fda4af';
  const plotLeft = 60;
  const plotRight = width - 26;
  const plotTop = 66;
  const plotBottom = height - 62;
  const plotW = Math.max(120, plotRight - plotLeft);
  const plotH = Math.max(1, plotBottom - plotTop);

  const values = list.map((entry) => Math.max(0, Number(entry[metric]) || 0));
  const maxValue = values.length ? Math.max(...values) : 0;
  // Keep the frame budgets in the legend. Including both full budgets in the
  // domain made every sub-100 µs world look exactly four pixels tall.
  const step = Math.max(1, Math.ceil(maxValue * 1.1 / 4));
  const domainMax = 4 * step;
  const scaleY = value => plotBottom - (clamp(value, 0, domainMax) / domainMax) * plotH;
  const ticks = Array.from({ length: 5 }, (_, i) => {
    const value = step * i;
    const y = roundTo(scaleY(value), 2);
    return `<line x1="${plotLeft}" x2="${plotRight}" y1="${y}" y2="${y}" stroke="#94a3b8" opacity="0.16"/>
      <text x="${plotLeft - 13}" y="${y + 4}" text-anchor="end" fill="#94a3b8" font-size="11">${formatInt(value)}</text>`;
  }).join('');
  const budgetMarkup = `<g class="wbc-budget-guides" aria-hidden="true">
      ${ticks}
      <text x="${plotRight - 188}" y="36" text-anchor="end" fill="#7dd3fc" font-size="12" font-weight="600">120 Hz budget · ${formatBudgetUs(budget120)}</text>
      <text x="${plotRight}" y="36" text-anchor="end" fill="#fca5a5" font-size="12" font-weight="600">90 Hz budget · ${formatBudgetUs(budget90)}</text>
    </g>`;

  let barsMarkup = '';
  if (!list.length) {
    barsMarkup = `<text x="${roundTo(plotLeft + plotW / 2, 1)}" y="${roundTo(plotTop + plotH / 2, 1)}" text-anchor="middle" fill="#94a3b8" font-size="13" font-family="Inter, system-ui, sans-serif">No benchmark worlds match this filter</text>`;
  } else {
    const slot = plotW / list.length;
    const barW = Math.min(64, Math.max(12, slot * 0.52));
    barsMarkup = list
      .map((entry, index) => {
        const value = values[index];
        const isHighlighted = highlightId !== null && entry.id === highlightId;
        const dimmed = highlightId !== null && !isHighlighted;
        const targetHz = Number(entry.targetHz) || 0;
        const budgetUs = getBudgetUs(entry);
        const pct = budgetUs > 0 ? (value / budgetUs) * 100 : 0;
        const cx = plotLeft + slot * (index + 0.5);
        const x = cx - barW / 2;
        const yTop = scaleY(value);
        const barH = plotBottom - yTop;
        const yBar = plotBottom - barH;
        const labelY = Math.max(plotTop + 12, yBar - 7);
        const fill = metric === 'meanUs' ? `url(#${prefix}-frame-cyan)` : `url(#${prefix}-frame-crimson)`;
        const opacity = dimmed ? 0.55 : 0.96;
        const stroke = isHighlighted ? '#f8fafc' : 'none';
        const strokeWidth = isHighlighted ? 1.5 : 0;
        const barLabel = width < 520 ? String(index + 1) : shortLabelFor(entry);
        return `<g class="wbc-bar${isHighlighted ? ' is-highlighted' : ''}" data-world-id="${escapeHtml(entry.id)}" data-metric="${metric}" data-target-hz="${escapeHtml(targetHz)}" data-value="${escapeHtml(value)}" tabindex="0" role="button" aria-label="${escapeHtml(`${entry.name}: ${metricShort} ${formatMicros(value)} at ${targetHz} Hz, ${formatPct(pct)} of budget`)}">
          <title>${escapeHtml(entry.name)} — ${escapeHtml(metricLabel)} ${escapeHtml(formatMicros(value))} (${escapeHtml(formatPct(pct))} of ${escapeHtml(formatBudgetUs(budgetUs))} budget @ ${escapeHtml(targetHz)} Hz)</title>
          <rect class="wbc-bar-hit" x="${roundTo(cx - slot / 2, 2)}" y="${plotTop}" width="${roundTo(slot, 2)}" height="${plotH}" fill="transparent"/>
          <rect class="wbc-bar-fill" x="${roundTo(x, 2)}" y="${roundTo(yBar, 2)}" width="${roundTo(barW, 2)}" height="${roundTo(barH, 2)}" rx="3" fill="${fill}" opacity="${opacity}" stroke="${stroke}" stroke-width="${strokeWidth}"/>
          <text class="wbc-bar-value" x="${roundTo(cx, 2)}" y="${roundTo(labelY, 2)}" text-anchor="middle" fill="${isHighlighted ? '#f8fafc' : accent}" font-size="11" font-weight="700" font-family="Inter, system-ui, sans-serif">${escapeHtml(formatMicros(value))}</text>
          <text class="wbc-bar-label" x="${roundTo(cx, 2)}" y="${roundTo(plotBottom + 20, 2)}" text-anchor="middle" fill="#cbd5e1" font-size="11" font-weight="600" font-family="Inter, system-ui, sans-serif">${escapeHtml(barLabel)}</text>
          <text class="wbc-bar-hz" x="${roundTo(cx, 2)}" y="${roundTo(plotBottom + 34, 2)}" text-anchor="middle" fill="#64748b" font-size="9" font-family="Inter, system-ui, sans-serif">${escapeHtml(targetHz)} Hz</text>
        </g>`;
      })
      .join('');
  }

  const title = `${metricLabel} vs refresh budget — ${list.length} Blood XR WASM world${list.length === 1 ? '' : 's'}`;
  const desc = list.length
    ? `Bar chart of ${metricLabel.toLowerCase()} in microseconds per world, plotted on a linear scale from 0 to ${formatBudgetUs(domainMax)}. Refresh budgets are shown separately for comparison.`
    : 'Empty benchmark chart.';

  return `<svg xmlns="http://www.w3.org/2000/svg" class="wbc-svg wbc-frame-svg" role="img" aria-label="${escapeHtml(ariaLabel)}" viewBox="0 0 ${width} ${height}" width="${width}" height="${height}" preserveAspectRatio="xMidYMid meet" font-family="Inter, system-ui, sans-serif">
  <title>${escapeHtml(title)}</title>
  <desc>${escapeHtml(desc)}</desc>
  ${defs}
  <rect class="wbc-chart-bg" x="0" y="0" width="${width}" height="${height}" rx="18" fill="#04060b"/>
  <rect class="wbc-plot-bg" x="${plotLeft - 8}" y="${plotTop - 8}" width="${plotW + 16}" height="${plotH + 16}" rx="12" fill="rgba(8,13,23,0.72)" stroke="rgba(148,163,184,0.14)" stroke-width="1"/>
  <text x="${plotLeft}" y="36" fill="#cbd5e1" font-size="12" font-weight="600">${width >= 620 ? 'UPDATE TIME (µs) · LOWER IS BETTER' : 'µs'}</text>
  ${budgetMarkup}
  <line x1="${plotLeft}" x2="${plotRight}" y1="${plotBottom}" y2="${plotBottom}" stroke="rgba(148,163,184,0.34)" stroke-width="1"/>
  ${barsMarkup}
</svg>`;
}

export function buildSizeComparisonSvg(entries = WASM_BENCHMARK_DATASET, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const list = Array.isArray(entries) ? entries.filter((entry) => entry && typeof entry === 'object') : [];
  const highlightId = opts.highlightId ? String(opts.highlightId) : null;
  const prefix = sanitizeIdPrefix(opts.idPrefix);
  const { width, height } = widthHeight(opts, 920, 470);

  const ariaLabel = list.length
    ? `Raw and gzip payload size in kilobytes for ${list.length} compiled Blood Aura WASM XR world${list.length === 1 ? '' : 's'}`
    : 'No benchmark worlds to chart for raw and gzip payload size';

  const defs = `<defs>
      <linearGradient id="${prefix}-size-raw" x1="0" y1="0" x2="1" y2="0">
        <stop offset="0%" stop-color="#7f1d1d"/>
        <stop offset="55%" stop-color="#dc2626"/>
        <stop offset="100%" stop-color="#ff5a6e"/>
      </linearGradient>
      <linearGradient id="${prefix}-size-gzip" x1="0" y1="0" x2="1" y2="0">
        <stop offset="0%" stop-color="#0369a1"/>
        <stop offset="55%" stop-color="#38bdf8"/>
        <stop offset="100%" stop-color="#bae6fd"/>
      </linearGradient>
    </defs>`;

  const labelLeft = 138;
  const valueRight = 122;
  const plotLeft = labelLeft;
  const plotRight = width - valueRight;
  const plotTop = 66;
  const plotBottom = height - 34;
  const plotW = Math.max(120, plotRight - plotLeft);
  const plotH = Math.max(100, plotBottom - plotTop);

  const rows = list.map((entry) => {
    const rawBytes = Number(entry.rawBytes ?? entry.bytes) || 0;
    const rawKb = rawBytes / 1000;
    const gzipKb = Number(entry.gzipKb) || getGzipBytes(entry) / 1000;
    return { entry, rawBytes, rawKb, gzipKb };
  });

  const maxKbRaw = rows.length ? Math.max(...rows.map((row) => Math.max(row.rawKb, row.gzipKb))) : 0;
  const domainMax = Math.max(1, maxKbRaw) * 1.06;
  const scaleX = (kb) => plotLeft + (clamp(kb, 0, domainMax) / domainMax) * plotW;

  const ticks = [0, 0.25, 0.5, 0.75, 1].map((fraction, index) => {
    const x = plotLeft + plotW * fraction;
    const value = domainMax * fraction;
    const anchor = index === 0 ? 'start' : index === 4 ? 'end' : 'middle';
    const tickLabel = fraction === 0 ? '0 KB' : `${formatInt(Math.round(value))} KB`;
    return `<line class="wbc-grid-line" x1="${roundTo(x, 2)}" x2="${roundTo(x, 2)}" y1="${plotTop}" y2="${plotBottom}" stroke="rgba(148,163,184,0.12)" stroke-width="1"/>
      <text x="${roundTo(x, 2)}" y="${plotTop - 10}" text-anchor="${anchor}" fill="#64748b" font-size="10" font-family="Inter, system-ui, sans-serif">${escapeHtml(tickLabel)}</text>`;
  }).join('');

  let rowsMarkup = '';
  if (!rows.length) {
    rowsMarkup = `<text x="${roundTo(plotLeft + plotW / 2, 1)}" y="${roundTo(plotTop + plotH / 2, 1)}" text-anchor="middle" fill="#94a3b8" font-size="13" font-family="Inter, system-ui, sans-serif">No benchmark worlds match this filter</text>`;
  } else {
    const rowH = plotH / rows.length;
    const barH = Math.min(12, Math.max(5, rowH * 0.26));
    const gap = 2;
    rowsMarkup = rows
      .map((row, index) => {
        const rowTop = plotTop + rowH * index;
        const centerY = rowTop + rowH / 2;
        const groupH = barH * 2 + gap;
        const yRaw = centerY - groupH / 2;
        const yGzip = yRaw + barH + gap;
        const rawW = Math.max(2, scaleX(row.rawKb) - plotLeft);
        const gzipW = Math.max(2, scaleX(row.gzipKb) - plotLeft);
        const isHighlighted = highlightId !== null && row.entry.id === highlightId;
        const dimmed = highlightId !== null && !isHighlighted;
        const opacity = dimmed ? 0.58 : 0.96;
        const rawLabelX = Math.min(width - 4, plotLeft + rawW + 7);
        const gzipLabelX = Math.min(width - 4, plotLeft + gzipW + 7);
        return `<g class="wbc-size-row${isHighlighted ? ' is-highlighted' : ''}" data-world-id="${escapeHtml(row.entry.id)}" data-target-hz="${escapeHtml(Number(row.entry.targetHz) || 0)}" data-raw-kb="${escapeHtml(roundTo(row.rawKb, 2))}" data-gzip-kb="${escapeHtml(row.gzipKb)}" tabindex="0" role="button" aria-label="${escapeHtml(`${row.entry.name}: ${formatKb(row.rawKb)} raw, ${formatKb(row.gzipKb)} gzip`)}">
          <title>${escapeHtml(row.entry.name)} — ${escapeHtml(formatKb(row.rawKb))} raw (${escapeHtml(formatInt(row.rawBytes))} B) · ${escapeHtml(formatKb(row.gzipKb))} gzip</title>
          <rect class="wbc-size-row-bg" x="8" y="${roundTo(rowTop + 2, 2)}" width="${width - 16}" height="${roundTo(Math.max(8, rowH - 4), 2)}" rx="8" fill="${isHighlighted ? 'rgba(220,38,38,0.10)' : 'transparent'}" stroke="${isHighlighted ? 'rgba(248,250,252,0.28)' : 'none'}" stroke-width="1"/>
          <rect class="wbc-size-hit" x="8" y="${roundTo(rowTop, 2)}" width="${width - 16}" height="${roundTo(rowH, 2)}" fill="transparent"/>
          <text class="wbc-size-label" x="${plotLeft - 12}" y="${roundTo(centerY + 4, 2)}" text-anchor="end" fill="${isHighlighted ? '#f8fafc' : '#cbd5e1'}" font-size="11" font-weight="600" font-family="Inter, system-ui, sans-serif">${escapeHtml(shortLabelFor(row.entry))}</text>
          <rect class="wbc-size-raw" x="${plotLeft}" y="${roundTo(yRaw, 2)}" width="${roundTo(rawW, 2)}" height="${roundTo(barH, 2)}" rx="2.5" fill="url(#${prefix}-size-raw)" opacity="${opacity}"/>
          <text class="wbc-size-raw-value" x="${roundTo(rawLabelX, 2)}" y="${roundTo(yRaw + barH - 2, 2)}" fill="#fca5a5" font-size="10" font-weight="700" font-family="Inter, system-ui, sans-serif">${escapeHtml(formatKb(row.rawKb))} raw</text>
          <rect class="wbc-size-gzip" x="${plotLeft}" y="${roundTo(yGzip, 2)}" width="${roundTo(gzipW, 2)}" height="${roundTo(barH, 2)}" rx="2.5" fill="url(#${prefix}-size-gzip)" opacity="${opacity}"/>
          <text class="wbc-size-gzip-value" x="${roundTo(gzipLabelX, 2)}" y="${roundTo(yGzip + barH - 2, 2)}" fill="#7dd3fc" font-size="10" font-weight="700" font-family="Inter, system-ui, sans-serif">${escapeHtml(formatKb(row.gzipKb))} gz</text>
        </g>`;
      })
      .join('');
  }

  const title = `Raw vs gzip payload footprint — ${list.length} compiled WASM world${list.length === 1 ? '' : 's'}`;
  const desc = list.length
    ? `Horizontal grouped bar chart comparing raw compiled WASM kilobytes (crimson) against gzip payload kilobytes (cyan) for ${list.length} Blood XR worlds.`
    : 'Empty payload footprint chart.';

  return `<svg xmlns="http://www.w3.org/2000/svg" class="wbc-svg wbc-size-svg" role="img" aria-label="${escapeHtml(ariaLabel)}" viewBox="0 0 ${width} ${height}" width="${width}" height="${height}" preserveAspectRatio="xMidYMid meet" font-family="Inter, system-ui, sans-serif">
  <title>${escapeHtml(title)}</title>
  <desc>${escapeHtml(desc)}</desc>
  ${defs}
  <rect class="wbc-chart-bg" x="0" y="0" width="${width}" height="${height}" rx="18" fill="#04060b"/>
  <rect class="wbc-plot-bg" x="${plotLeft - 8}" y="${plotTop - 8}" width="${plotW + 16}" height="${plotH + 16}" rx="12" fill="rgba(8,13,23,0.72)" stroke="rgba(148,163,184,0.14)" stroke-width="1"/>
  <g class="wbc-legend" aria-hidden="true">
    <rect x="${plotLeft}" y="20" width="12" height="10" rx="2" fill="url(#${prefix}-size-raw)"/>
    <text x="${plotLeft + 18}" y="29" fill="#e2e8f0" font-size="11" font-weight="600" font-family="Inter, system-ui, sans-serif">Raw WASM (KB)</text>
    <rect x="${plotLeft + 152}" y="20" width="12" height="10" rx="2" fill="url(#${prefix}-size-gzip)"/>
    <text x="${plotLeft + 170}" y="29" fill="#e2e8f0" font-size="11" font-weight="600" font-family="Inter, system-ui, sans-serif">Gzip payload (KB)</text>
  </g>
  <text x="${width - 26}" y="29" text-anchor="end" fill="#94a3b8" font-size="11" font-weight="600" font-family="Inter, system-ui, sans-serif">${escapeHtml(list.length)} COMPILED BINAR${list.length === 1 ? 'Y' : 'IES'}</text>
  ${ticks}
  <line x1="${plotLeft}" x2="${plotLeft}" y1="${plotTop}" y2="${plotBottom}" stroke="rgba(148,163,184,0.28)" stroke-width="1"/>
  ${rowsMarkup}
</svg>`;
}

/* ─────────────────────────────────────────────────────────────────────────────
   5. Live in-browser timing probe (injectable clock, works headless)
   ───────────────────────────────────────────────────────────────────────────── */

// The worker owns its WASM instances. Terminating it also cancels any downloads.
export async function runLiveTimingProbe(entries = WASM_BENCHMARK_DATASET, options = {}) {
  const list = Array.isArray(entries) ? entries.filter(Boolean) : [];
  if (!list.length) return [];
  const { signal, onProgress, samples } = options;
  signal?.throwIfAborted();
  if (options.now || options.fetch || typeof Worker === 'undefined') {
    const { measureWorlds } = await import('./xr-bench-worker.js');
    return measureWorlds(list, options);
  }
  const worker = new Worker(new URL('./xr-bench-worker.js', import.meta.url), { type: 'module' });
  let abort;
  try {
    return await new Promise((resolve, reject) => {
      abort = () => {
        const reason = signal?.reason;
        if (reason !== undefined) {
          reject(reason);
          return;
        }
        const error = new Error('The timing probe was aborted.');
        error.name = 'AbortError';
        reject(error);
      };
      signal?.addEventListener('abort', abort, { once: true });
      worker.onerror = () => reject(new Error('Could not start the WASM timing worker.'));
      worker.onmessageerror = () => reject(new Error('Could not read the timing results.'));
      worker.onmessage = ({ data } = {}) => {
        if (!data || typeof data !== 'object') {
          reject(new Error('Could not read the timing results.'));
        } else if (data.error) {
          reject(new Error(String(data.error)));
        } else if (Array.isArray(data.results)) {
          resolve(data.results);
        } else if (typeof data.completed === 'number') {
          onProgress?.(data.completed);
        } else {
          reject(new Error('Could not read the timing results.'));
        }
      };
      worker.postMessage({ entries: list, samples });
    });
  } finally {
    signal?.removeEventListener('abort', abort);
    worker.terminate();
  }
}

/* ─────────────────────────────────────────────────────────────────────────────
   6. Scoped obsidian-glass CSS (injected once into document.head)
   ───────────────────────────────────────────────────────────────────────────── */

export const WASM_BENCH_STYLE_ID = 'wasm-bench-charts-styles';

export const WASM_BENCH_CSS = `
/* Blood Aura — Compiled WASM XR Benchmark Charts (obsidian glass, crimson + cyan) */
.wbc-root {
  --wbc-bg: #04060b;
  --wbc-panel: rgba(10, 15, 26, 0.78);
  --wbc-panel-strong: rgba(14, 21, 35, 0.92);
  --wbc-line: rgba(148, 163, 184, 0.16);
  --wbc-line-strong: rgba(56, 189, 248, 0.38);
  --wbc-text: #e8eef8;
  --wbc-muted: #94a3b8;
  --wbc-dim: #64748b;
  --wbc-crimson: #dc2626;
  --wbc-crimson-bright: #ff5a6e;
  --wbc-cyan: #38bdf8;
  --wbc-cyan-soft: #bae6fd;
  --wbc-mint: #34d399;
  --wbc-amber: #fbbf24;
  --wbc-radius: 22px;
  position: relative;
  box-sizing: border-box;
  width: 100%;
  color: var(--wbc-text);
  font-family: Inter, "Segoe UI", system-ui, -apple-system, sans-serif;
  font-size: 14px;
  line-height: 1.5;
  background:
    radial-gradient(circle at 10% -12%, rgba(220, 38, 38, 0.18), transparent 42%),
    radial-gradient(circle at 92% 0%, rgba(56, 189, 248, 0.14), transparent 46%),
    var(--wbc-bg);
  border: 1px solid var(--wbc-line);
  border-radius: var(--wbc-radius);
  padding: clamp(16px, 2.6vw, 28px);
  overflow: hidden;
  backdrop-filter: blur(14px);
  -webkit-backdrop-filter: blur(14px);
  box-shadow: 0 24px 70px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.05);
}
.wbc-root *, .wbc-root *::before, .wbc-root *::after {
  box-sizing: border-box;
}
.wbc-root .wbc-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
  margin-bottom: 18px;
}
.wbc-root .wbc-head-copy {
  flex: 1 1 340px;
  min-width: 0;
}
.wbc-root .wbc-kicker {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.12em;
  text-transform: uppercase;
  color: var(--wbc-cyan);
}
.wbc-root .wbc-kicker::before {
  content: "";
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--wbc-crimson);
  box-shadow: 0 0 12px rgba(220, 38, 38, 0.9);
}
.wbc-root .wbc-title {
  margin: 8px 0 6px;
  font-size: clamp(21px, 3vw, 30px);
  line-height: 1.15;
  letter-spacing: -0.02em;
  color: #f8fafc;
}
.wbc-root .wbc-title-accent {
  background: linear-gradient(100deg, var(--wbc-crimson-bright), var(--wbc-cyan));
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.wbc-root .wbc-lede {
  margin: 0;
  max-width: 64ch;
  color: var(--wbc-muted);
  font-size: 13px;
}
.wbc-root .wbc-summary {
  display: grid;
  grid-template-columns: repeat(2, minmax(148px, 1fr));
  gap: 8px;
  flex: 1 1 360px;
  max-width: 560px;
}
.wbc-root .wbc-chip {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 9px 12px;
  border-radius: 12px;
  border: 1px solid var(--wbc-line);
  background: linear-gradient(160deg, rgba(15, 23, 42, 0.82), rgba(4, 6, 11, 0.78));
  min-width: 0;
}
.wbc-root .wbc-chip-label {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--wbc-dim);
}
.wbc-root .wbc-chip-value {
  font-size: 12px;
  font-weight: 700;
  color: #f1f5f9;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.wbc-root .wbc-chip-value.is-mint {
  color: var(--wbc-mint);
}
.wbc-root .wbc-chip-value.is-cyan {
  color: var(--wbc-cyan);
}
.wbc-root .wbc-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 14px 18px;
  padding: 14px;
  margin-bottom: 14px;
  border-radius: 16px;
  border: 1px solid var(--wbc-line);
  background: var(--wbc-panel);
}
.wbc-root .wbc-control-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}
.wbc-root .wbc-control-label {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--wbc-dim);
}
.wbc-root .wbc-pill-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.wbc-root .wbc-pill {
  appearance: none;
  border: 1px solid var(--wbc-line);
  background: rgba(15, 23, 42, 0.7);
  color: #cbd5e1;
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.2;
  padding: 8px 12px;
  border-radius: 999px;
  cursor: pointer;
  transition: background 140ms ease, border-color 140ms ease, color 140ms ease, transform 140ms ease;
}
.wbc-root .wbc-pill:hover {
  border-color: var(--wbc-line-strong);
  color: #f8fafc;
  transform: translateY(-1px);
}
.wbc-root .wbc-pill.is-active, .wbc-root .wbc-pill[aria-pressed="true"] {
  border-color: rgba(220, 38, 38, 0.72);
  background: linear-gradient(140deg, rgba(220, 38, 38, 0.34), rgba(56, 189, 248, 0.16));
  color: #ffffff;
  box-shadow: 0 0 0 1px rgba(220, 38, 38, 0.22), 0 8px 22px rgba(220, 38, 38, 0.16);
}
.wbc-root .wbc-probe-btn {
  appearance: none;
  border: 1px solid rgba(56, 189, 248, 0.48);
  background: linear-gradient(120deg, rgba(220, 38, 38, 0.9), rgba(185, 28, 28, 0.72) 48%, rgba(14, 116, 144, 0.9));
  color: #ffffff;
  font: inherit;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.01em;
  padding: 10px 15px;
  border-radius: 12px;
  cursor: pointer;
  box-shadow: 0 10px 28px rgba(220, 38, 38, 0.22), inset 0 1px 0 rgba(255, 255, 255, 0.18);
  transition: filter 140ms ease, transform 140ms ease;
}
.wbc-root .wbc-probe-btn:hover {
  filter: brightness(1.12);
  transform: translateY(-1px);
}
.wbc-root button:focus-visible, .wbc-root [tabindex]:focus-visible {
  outline: 2px solid var(--wbc-cyan);
  outline-offset: 2px;
}
.wbc-root .wbc-probe-status {
  margin: 0;
  font-size: 11px;
  color: var(--wbc-dim);
}
.wbc-root .wbc-detail {
  margin-bottom: 16px;
}
.wbc-root .wbc-detail-card {
  position: relative;
  padding: 14px 16px;
  border-radius: 16px;
  border: 1px solid var(--wbc-line);
  background:
    linear-gradient(135deg, rgba(220, 38, 38, 0.09), transparent 44%),
    linear-gradient(225deg, rgba(56, 189, 248, 0.09), transparent 48%),
    var(--wbc-panel-strong);
  overflow: hidden;
}
.wbc-root .wbc-detail-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}
.wbc-root .wbc-detail-kicker {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--wbc-cyan);
}
.wbc-root .wbc-detail-title {
  margin: 3px 0 2px;
  font-size: 18px;
  color: #f8fafc;
  letter-spacing: -0.01em;
}
.wbc-root .wbc-detail-id {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11px;
  color: var(--wbc-dim);
}
.wbc-root .wbc-verdict {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.04em;
  border: 1px solid rgba(52, 211, 153, 0.35);
  background: rgba(52, 211, 153, 0.12);
  color: var(--wbc-mint);
}
.wbc-root .wbc-live-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  background: rgba(220, 38, 38, 0.2);
  border: 1px solid rgba(220, 38, 38, 0.55);
  color: #fecaca;
}
.wbc-root .wbc-live-badge::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--wbc-crimson-bright);
  box-shadow: 0 0 10px rgba(255, 90, 110, 0.9);
}
.wbc-root .wbc-live-banner {
  margin: 0 0 10px;
  padding: 7px 10px;
  border-radius: 10px;
  border: 1px dashed rgba(220, 38, 38, 0.45);
  background: rgba(220, 38, 38, 0.09);
  color: #fecaca;
  font-size: 11px;
}
.wbc-root .wbc-detail-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(132px, 1fr));
  gap: 8px;
  margin: 0;
}
.wbc-root .wbc-detail-stat {
  padding: 9px 10px;
  border-radius: 11px;
  border: 1px solid rgba(148, 163, 184, 0.11);
  background: rgba(4, 6, 11, 0.48);
}
.wbc-root .wbc-detail-stat dt {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.07em;
  text-transform: uppercase;
  color: var(--wbc-dim);
}
.wbc-root .wbc-detail-stat dd {
  margin: 3px 0 1px;
  font-size: 15px;
  font-weight: 700;
  color: #f8fafc;
}
.wbc-root .wbc-detail-stat small {
  display: block;
  font-size: 10px;
  color: var(--wbc-muted);
}
.wbc-root .wbc-panels {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.wbc-root .wbc-panel {
  padding: 14px;
  border-radius: 18px;
  border: 1px solid var(--wbc-line);
  background: var(--wbc-panel);
  transition: border-color 160ms ease, box-shadow 160ms ease;
}
.wbc-root .wbc-panel.is-primary {
  border-color: rgba(56, 189, 248, 0.34);
  box-shadow: 0 0 0 1px rgba(56, 189, 248, 0.08), 0 18px 44px rgba(0, 0, 0, 0.32);
}
.wbc-root .wbc-panel-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px 14px;
  margin-bottom: 10px;
}
.wbc-root .wbc-panel-title {
  margin: 0;
  font-size: 15px;
  letter-spacing: -0.01em;
  color: #f1f5f9;
}
.wbc-root .wbc-panel-sub {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--wbc-muted);
}
.wbc-root .wbc-panel-tag {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.08em;
  color: var(--wbc-dim);
  white-space: nowrap;
}
.wbc-root .wbc-compact-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 5px 8px;
  width: 100%;
  min-height: 48px;
  padding: 9px 8px;
  font: inherit;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  color: #e2e8f0;
  background: transparent;
  border-radius: 8px;
  border: 1px solid transparent;
  cursor: pointer;
}
.wbc-root .wbc-compact-row[aria-pressed=true] {
  border-color: #38bdf8;
  background: rgba(56,189,248,0.09);
}
.wbc-root .wbc-compact-track {
  display: grid;
  gap: 3px;
  width: 100%;
}
.wbc-root .wbc-compact-track i {
  border-radius: 4px;
  height: 6px;
  background: #fb7185;
}
.wbc-root .wbc-compact-track i + i {
  background: #38bdf8;
}
.wbc-root .wbc-svg {
  display: block;
  width: 100%;
  height: auto;
  border-radius: 14px;
  overflow: visible;
}
.wbc-root .wbc-bar, .wbc-root .wbc-size-row {
  cursor: pointer;
  transition: opacity 140ms ease;
}
.wbc-root .wbc-bar:hover .wbc-bar-fill, .wbc-root .wbc-bar.is-highlighted .wbc-bar-fill {
  filter: drop-shadow(0 0 8px rgba(220, 38, 38, 0.55));
}
.wbc-root .wbc-size-row:hover .wbc-size-row-bg, .wbc-root .wbc-size-row.is-highlighted .wbc-size-row-bg {
  fill: rgba(56, 189, 248, 0.1);
  stroke: rgba(248, 250, 252, 0.28);
}
.wbc-root .wbc-table-wrap {
  width: 100%;
  overflow-x: auto;
  border-radius: 14px;
  border: 1px solid var(--wbc-line);
  background: rgba(4, 6, 11, 0.42);
}
.wbc-root .wbc-table {
  width: 100%;
  min-width: 720px;
  border-collapse: collapse;
  font-size: 12px;
}
.wbc-root .wbc-table-caption {
  caption-side: top;
  text-align: left;
  padding: 10px 12px;
  font-size: 11px;
  color: var(--wbc-muted);
  border-bottom: 1px solid var(--wbc-line);
}
.wbc-root .wbc-table th, .wbc-root .wbc-table td {
  padding: 9px 10px;
  text-align: left;
  border-bottom: 1px solid rgba(148, 163, 184, 0.09);
  vertical-align: middle;
}
.wbc-root .wbc-table thead th {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--wbc-dim);
  background: rgba(15, 23, 42, 0.55);
}
.wbc-root .wbc-table tbody tr:last-child th, .wbc-root .wbc-table tbody tr:last-child td {
  border-bottom: 0;
}
.wbc-root .wbc-table-row {
  cursor: pointer;
  transition: background 120ms ease;
}
.wbc-root .wbc-table-row:hover, .wbc-root .wbc-table-row.is-highlighted {
  background: linear-gradient(90deg, rgba(220, 38, 38, 0.12), rgba(56, 189, 248, 0.06));
}
.wbc-root .wbc-table-name-cell {
  font-weight: 600;
  color: #e2e8f0;
}
.wbc-root .wbc-table-name {
  display: block;
  font: inherit;
  color: inherit;
  background: transparent;
  cursor: pointer;
  padding: 0;
  border: 0;
  white-space: nowrap;
}
.wbc-root .wbc-table-id {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 10px;
  color: var(--wbc-dim);
}
.wbc-root .wbc-num {
  text-align: right;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.wbc-root .wbc-hz-badge {
  display: inline-flex;
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 700;
  border: 1px solid rgba(56, 189, 248, 0.35);
  background: rgba(56, 189, 248, 0.1);
  color: var(--wbc-cyan);
}
.wbc-root .wbc-hz-90 {
  border-color: rgba(248, 113, 113, 0.35);
  background: rgba(220, 38, 38, 0.12);
  color: #fca5a5;
}
.wbc-root .wbc-pct-cell strong {
  color: var(--wbc-mint);
}
.wbc-root .wbc-pct-sub {
  display: block;
  font-size: 9px;
  color: var(--wbc-dim);
}
.wbc-root .wbc-headroom-pill {
  display: inline-flex;
  padding: 2px 7px;
  border-radius: 999px;
  border: 1px solid rgba(52, 211, 153, 0.3);
  background: rgba(52, 211, 153, 0.08);
  color: #a7f3d0;
  font-size: 10px;
  font-weight: 700;
}
.wbc-root .wbc-table-verdict {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.05em;
  color: var(--wbc-mint);
  white-space: nowrap;
}
.wbc-root .wbc-verdict-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 5px;
  border-radius: 50%;
  background: var(--wbc-mint);
  box-shadow: 0 0 8px rgba(52, 211, 153, 0.7);
}
.wbc-root .wbc-verdict-dot.is-warn {
  background: var(--wbc-amber);
  box-shadow: 0 0 8px rgba(251, 191, 36, 0.7);
}
.wbc-root .wbc-table-note {
  margin: 9px 2px 0;
  font-size: 11px;
  color: var(--wbc-muted);
}
.wbc-root .wbc-footnote {
  margin: 14px 2px 0;
  font-size: 11px;
  color: var(--wbc-dim);
}
@media (max-width: 760px) {
  .wbc-root .wbc-summary {
    grid-template-columns: 1fr;
    max-width: none;
  }
  .wbc-root .wbc-controls {
    align-items: stretch;
  }
  .wbc-root .wbc-control-group {
    flex: 1 1 100%;
  }
  .wbc-root .wbc-probe-btn {
    width: 100%;
  }
}
@media (prefers-reduced-motion: reduce) {
  .wbc-root *, .wbc-root *::before, .wbc-root *::after {
    animation-duration: 0.001ms !important;
    animation-iteration-count: 1 !important;
    transition-duration: 0.001ms !important;
    scroll-behavior: auto !important;
  }
}
`;

export function ensureWasmBenchStyles(doc) {
  if (!doc || !doc.head || typeof doc.createElement !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(WASM_BENCH_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = WASM_BENCH_STYLE_ID;
  style.textContent = WASM_BENCH_CSS;
  doc.head.appendChild(style);
  return style;
}

/* ─────────────────────────────────────────────────────────────────────────────
   7. Interactive mount — markup helpers
   ───────────────────────────────────────────────────────────────────────────── */

function metricDef(metricId) {
  return METRIC_BY_ID[metricId] || BENCH_METRICS[0];
}

function filterDef(filterId) {
  return FILTER_BY_ID[filterId] || BENCH_FILTERS[0];
}

function findDataTarget(target, attr) {
  let node = target;
  let depth = 0;
  while (node && typeof node === 'object' && depth < 40) {
    if (typeof node.getAttribute === 'function') {
      const value = node.getAttribute(attr);
      if (value !== null && value !== undefined) return node;
    }
    if (node.parentElement) {
      node = node.parentElement;
    } else if (node.parentNode && node.parentNode !== node) {
      node = node.parentNode;
    } else {
      break;
    }
    depth += 1;
  }
  if (target && typeof target.closest === 'function') {
    try {
      return target.closest(`[${attr}]`);
    } catch {
      return null;
    }
  }
  return null;
}

function renderMetricButtons(state) {
  return BENCH_METRICS.map((metric) => {
    const active = state.metric === metric.id;
    return `<button type="button" class="wbc-pill${active ? ' is-active' : ''}" data-wbc-action="metric" data-wbc-metric="${escapeHtml(metric.id)}" aria-pressed="${active ? 'true' : 'false'}">${escapeHtml(metric.label)}</button>`;
  }).join('');
}

function renderFilterButtons(state, totalCount) {
  return BENCH_FILTERS.map((filter) => {
    const active = state.filter === filter.id;
    const label = filter.id === 'all' ? `All ${totalCount}` : filter.label;
    return `<button type="button" class="wbc-pill${active ? ' is-active' : ''}" data-wbc-action="filter" data-wbc-filter="${escapeHtml(filter.id)}" aria-pressed="${active ? 'true' : 'false'}">${escapeHtml(label)}</button>`;
  }).join('');
}

function renderSummaryChips(summary, baseCount) {
  const fastest = summary.fastestWorld
    ? `${summary.fastestWorld.name} · ${formatMicros(summary.fastestWorld.meanUs)} mean`
    : '—';
  const highest = summary.highestP99
    ? `${summary.highestP99.name} · ${formatMicros(summary.highestP99.p99Us)} p99`
    : '—';
  const maxHeadroom = summary.maxHeadroomWorld
    ? `${summary.maxHeadroomWorld.name} · ${summary.maxHeadroomWorld.ratio.toFixed(1)}×`
    : '—';
  const chips = [
    ['Compiled worlds', `${baseCount} WASM · Blood XR 0.0.28`, ''],
    ['Total raw', `${formatInt(summary.totalRawBytes)} B · ${summary.totalRawMb.toFixed(2)} MB`, ''],
    ['Total gzip', `${formatKb(summary.totalGzipKb)} · ${formatInt(summary.totalGzipBytes)} B`, 'is-cyan'],
    ['Fastest mean', fastest, ''],
    ['Highest p99', highest, ''],
    ['Max headroom', maxHeadroom, 'is-cyan'],
    ['P99 budget used', `max ${formatPct(summary.maxP99BudgetPct)} of frame budget`, 'is-cyan'],
    ['Memory growth', `${summary.zeroLeakLabel} with no page growth · ${summary.totalGrowthPages} pages`, 'is-mint'],
  ];
  return chips
    .map(
      ([label, value, tone]) => `<div class="wbc-chip"><span class="wbc-chip-label">${escapeHtml(label)}</span><span class="wbc-chip-value${tone ? ` ${tone}` : ''}">${escapeHtml(value)}</span></div>`,
    )
    .join('');
}

function buildDetailCardHtml(entry, state) {
  if (!entry) {
    return `<aside class="wbc-detail-card" data-wbc-selected-id="">
      <div class="wbc-detail-head"><div><span class="wbc-detail-kicker">Selected world</span><h3 class="wbc-detail-title">No world selected</h3></div></div>
      <p class="wbc-lede">Choose a bar, row or table entry to inspect its frame time and payload metrics.</p>
    </aside>`;
  }

  const isLive = Boolean(state.liveById && state.liveById.has(entry.id));
  const live = state.liveById?.get(entry.id);
  const budgetUs = getBudgetUs(entry);
  const p99Us = Number(entry.p99Us) || 0;
  const meanUs = Number(entry.meanUs) || 0;
  const targetHz = Number(entry.targetHz) || 0;
  const growth = getPageGrowth(entry);
  const p99Pct = budgetUs > 0 ? (p99Us / budgetUs) * 100 : 0;
  const meanPct = budgetUs > 0 ? (meanUs / budgetUs) * 100 : 0;
  const headroom = getHeadroomRatio(entry);
  const rawBytes = Number(entry.rawBytes ?? entry.bytes) || 0;
  const rawKb = rawBytes / 1000;
  const gzipKb = Number(entry.gzipKb) || getGzipBytes(entry) / 1000;
  const gzipRatio = rawBytes > 0 ? (getGzipBytes(entry) / rawBytes) * 100 : 0;
  const baselineP99 = Number(entry.baselineP99Us ?? p99Us);
  const baselineMean = Number(entry.baselineMeanUs ?? meanUs);
  const passed = passesGate(entry);

  return `<aside class="wbc-detail-card" data-wbc-selected-id="${escapeHtml(entry.id)}" aria-live="polite" aria-atomic="true">
    <div class="wbc-detail-head">
      <div>
        <span class="wbc-detail-kicker">${isLive ? 'Live probe result' : 'Selected world'}</span>
        <h3 class="wbc-detail-title">${escapeHtml(entry.name || entry.id)}</h3>
        <code class="wbc-detail-id">${escapeHtml(entry.id)} · ${escapeHtml(targetHz)} Hz target</code>
      </div>
      <div class="wbc-detail-badges">
        ${isLive ? '<span class="wbc-live-badge">Live probe</span>' : ''}
        <span class="wbc-verdict">${passed ? 'PASS' : 'WATCH'} · ${escapeHtml(formatBudgetUs(budgetUs))}</span>
      </div>
    </div>
    ${
      isLive
        ? `<p class="wbc-live-banner">${live.frames.toLocaleString('en-US')} updates · ${live.samples} batches of ${live.batchSize} · baseline p99 ${escapeHtml(formatMicros(baselineP99))}, mean ${escapeHtml(formatMicros(baselineMean))}.</p>`
        : ''
    }
    <dl class="wbc-detail-grid">
      <div class="wbc-detail-stat"><dt>p99 frame</dt><dd>${escapeHtml(formatMicros(p99Us))}</dd><small>${escapeHtml(formatPct(p99Pct))} of ${escapeHtml(formatBudgetUs(budgetUs))} budget</small></div>
      <div class="wbc-detail-stat"><dt>Mean frame</dt><dd>${escapeHtml(formatMicros(meanUs))}</dd><small>${escapeHtml(formatPct(meanPct))} of budget</small></div>
      <div class="wbc-detail-stat"><dt>Headroom</dt><dd>${escapeHtml(`${headroom.toFixed(1)}×`)}</dd><small>budget ÷ p99 frame time</small></div>
      <div class="wbc-detail-stat"><dt>Frame budget</dt><dd>${escapeHtml(formatBudgetUs(budgetUs))}</dd><small>${escapeHtml(targetHz)} Hz refresh target</small></div>
      <div class="wbc-detail-stat"><dt>Raw WASM</dt><dd>${escapeHtml(formatKb(rawKb))}</dd><small>${escapeHtml(formatInt(rawBytes))} bytes raw</small></div>
      <div class="wbc-detail-stat"><dt>Gzip payload</dt><dd>${escapeHtml(formatKb(gzipKb))}</dd><small>${escapeHtml(formatPct(gzipRatio, 1))} of raw</small></div>
      <div class="wbc-detail-stat"><dt>Memory growth</dt><dd>${escapeHtml(String(growth))} pages</dd><small>${growth === 0 ? 'No growth after warmup' : 'growth detected'}</small></div>
    </dl>
  </aside>`;
}

function buildCompactChart(entries, metric, selectedId) {
  const size = metric === 'size';
  const value = entry => size ? entry.rawBytes / 1000 : entry[metric];
  const peak = Math.max(0.1, ...entries.map(value));
  return entries.map(entry => {
    const primary = value(entry);
    const compressed = getGzipBytes(entry) / 1000;
    const label = size
      ? `${formatKb(primary)} raw · ${formatKb(compressed)} gz`
      : `${formatMicros(primary)} · ${entry.targetHz} Hz`;
    return `<button type="button" class="wbc-compact-row" data-world-id="${escapeHtml(entry.id)}" aria-pressed="${entry.id === selectedId}">
      <span>${escapeHtml(shortLabelFor(entry))}</span><span>${escapeHtml(label)}</span>
      <span class="wbc-compact-track" aria-hidden="true">
        <i style="width:${roundTo(100 * primary / peak, 2)}%"></i>
        ${size ? `<i style="width:${roundTo(100 * compressed / peak, 2)}%"></i>` : ''}
      </span>
    </button>`;
  }).join('');
}

// Re-rendering replaces the controls. Keep keyboard focus on the same action,
// or on the selected world in its original panel, even after a re-sort.
function focusKey(element) {
  const panel = findDataTarget(element, 'data-wbc-panel');
  if (panel) return [panel.dataset.wbcPanel, findDataTarget(element, 'data-world-id')?.dataset.worldId].join('/');
  const { wbcAction, wbcMetric, wbcFilter } = element.dataset;
  if (['probe', 'cancel', 'baseline'].includes(wbcAction)) return 'probe';
  return [wbcAction, wbcMetric, wbcFilter].join('/');
}

function renderPanelWrap(key, primaryKey, title, subtitle, body, tag, isLive) {
  const isPrimary = key === primaryKey;
  return `<section class="wbc-panel${isPrimary ? ' is-primary' : ''}" data-wbc-panel="${escapeHtml(key)}" aria-label="${escapeHtml(title)}">
    <div class="wbc-panel-head">
      <div>
        <h3 class="wbc-panel-title">${escapeHtml(title)}</h3>
        <p class="wbc-panel-sub">${escapeHtml(subtitle)}</p>
      </div>
      <span class="wbc-panel-tag">${isLive && key === 'frame' ? '<span class="wbc-live-badge">Live probe</span> ' : ''}${escapeHtml(tag)}</span>
    </div>
    ${body}
  </section>`;
}

function pageIsHidden(doc) {
  return Boolean(doc && (doc.hidden === true || doc.visibilityState === 'hidden'));
}

/* ─────────────────────────────────────────────────────────────────────────────
   8. Interactive mount
   ───────────────────────────────────────────────────────────────────────────── */

export function mountWasmBenchCharts(containerEl, options = {}) {
  const target =
    typeof containerEl === 'string' && typeof document !== 'undefined' ? document.querySelector(containerEl) : containerEl;
  if (!containerEl || !target || typeof target !== 'object' || !('innerHTML' in target) || typeof target.querySelector !== 'function') {
    return null;
  }

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  ensureWasmBenchStyles(doc);

  const baseEntries = Array.isArray(opts.entries) && opts.entries.length
    ? opts.entries.filter((entry) => entry && typeof entry === 'object' && entry.id)
    : WASM_BENCHMARK_DATASET;
  const baseById = new Map(baseEntries.map((entry) => [String(entry.id), entry]));
  const usingDataset = baseEntries === WASM_BENCHMARK_DATASET;

  const requestedMetric = normalizeMetricId(opts.metric);
  const requestedFilter = normalizeFilterId(opts.filter);
  const defaultSelectedId =
    opts.selectedId && baseById.has(String(opts.selectedId))
      ? String(opts.selectedId)
      : baseById.has('blood-aura')
        ? 'blood-aura'
        : String(baseEntries[0]?.id ?? '');

  const state = {
    metric: requestedMetric || 'p99',
    filter: requestedFilter || 'all',
    sortAscending: opts.sortAscending !== false,
    selectedId: defaultSelectedId,
    hoveredId: null,
    liveById: null,
    controller: null,
    completed: 0,
    probeError: '',
    probeRuns: 0,
    lastProbe: null,
    destroyed: false,
  };

  const listeners = [];
  const compactWidth = 760;
  let compact = target.clientWidth > 0 && target.clientWidth < compactWidth;
  const Observer = doc?.defaultView?.ResizeObserver;
  const observer = Observer && new Observer(([entry]) => {
    const width = entry.contentRect.width;
    if (!width || state.destroyed || compact === (width < compactWidth)) return;
    compact = width < compactWidth;
    render();
  });

  function getMergedEntries() {
    if (!state.liveById) return baseEntries;
    return baseEntries.map(entry => mergedEntryById(entry.id));
  }

  function mergedEntryById(id) {
    const base = baseById.get(String(id));
    if (!base) return null;
    if (!state.liveById || !state.liveById.has(String(id))) return base;
    const live = state.liveById.get(String(id));
    return {
      ...base,
      meanUs: live.meanUs,
      p99Us: live.p99Us,
      pageGrowth: live.pageGrowth,
      pageGrowthPages: live.pageGrowth,
      baselineMeanUs: base.meanUs,
      baselineP99Us: base.p99Us,
      live: true,
    };
  }

  function getVisibleEntries() {
    const filtered = filterBenchmarkEntries(getMergedEntries(), state.filter);
    const active = metricDef(state.metric);
    return sortBenchmarkEntries(filtered, active.sortKey, state.sortAscending ? 'asc' : 'desc');
  }

  function render() {
    if (state.destroyed) return;
    const merged = getMergedEntries();
    const visible = getVisibleEntries();
    const summary = computeFleetSummary(merged);
    const activeMetric = metricDef(state.metric);
    const frameMetric = state.metric === 'mean' ? 'meanUs' : 'p99Us';
    const highlightId = state.selectedId;
    const hasLive = Boolean(state.liveById);
    const liveResultCount = state.liveById ? state.liveById.size : 0;

    const focusId =
      state.hoveredId && baseById.has(state.hoveredId)
        ? state.hoveredId
        : state.selectedId && baseById.has(state.selectedId)
          ? state.selectedId
          : String(baseEntries[0]?.id ?? '');
    const focusEntry = mergedEntryById(focusId);

    const frameSvg = compact ? buildCompactChart(visible, frameMetric, highlightId) : buildFrameTimeBarSvg(visible, {
      metric: frameMetric,
      highlightId,
      idPrefix: 'wbc',
    });
    const sizeSvg = compact ? buildCompactChart(visible, 'size', highlightId) : buildSizeComparisonSvg(visible, {
      highlightId,
      idPrefix: 'wbc',
    });
    const headroomTable = buildBudgetHeadroomTable(visible, { highlightId });

    const filterLabel = filterDef(state.filter).label;
    const filterLabelDisplay = state.filter === 'all' ? '' : filterLabel + ' · ';
    const frameTitle = `${frameMetric === 'meanUs' ? 'Mean' : 'p99'} update time`;
    const frameSubtitle =
      visible.length > 0
        ? `${filterLabelDisplay}${visible.length} world${visible.length === 1 ? '' : 's'} · ${hasLive ? 'This device · Mean and p99 of per-update batch averages, including simulated input.' : 'Median of 7 runs of 3,000 WASM updates in Node 26.10.0.'}`
        : 'No worlds match the active filter.';
    const sizeTitle = 'Raw vs Gzip WASM Footprint';
    const sizeSubtitle = 'Blood 0.0.28 · Raw and gzip level 9 sizes in decimal KB.';
    const headroomTitle = 'Refresh Budget Utilization';
    const headroomSubtitle = "p99 and mean frame time as a share of each world's 120 Hz / 90 Hz budget.";

    const panels = {
      frame: renderPanelWrap(
        'frame',
        activeMetric.id === 'gzip' ? 'size' : activeMetric.id === 'headroom' ? 'headroom' : 'frame',
        frameTitle,
        frameSubtitle,
        frameSvg,
        `${frameMetric === 'meanUs' ? 'mean' : 'p99'} µs · ${visible.length}/${baseEntries.length} worlds`,
        hasLive,
      ),
      size: renderPanelWrap(
        'size',
        activeMetric.id === 'gzip' ? 'size' : activeMetric.id === 'headroom' ? 'headroom' : 'frame',
        sizeTitle,
        sizeSubtitle,
        sizeSvg,
        `${visible.length}/${baseEntries.length} binaries`,
        false,
      ),
      headroom: renderPanelWrap(
        'headroom',
        activeMetric.id === 'gzip' ? 'size' : activeMetric.id === 'headroom' ? 'headroom' : 'frame',
        headroomTitle,
        headroomSubtitle,
        `<div class="wbc-table-wrap">${headroomTable}</div>`,
        `${summary.zeroLeakLabel} with no page growth`,
        hasLive,
      ),
    };

    const panelOrder =
      activeMetric.id === 'gzip'
        ? ['size', 'frame', 'headroom']
        : activeMetric.id === 'headroom'
          ? ['headroom', 'frame', 'size']
          : ['frame', 'size', 'headroom'];

    const probeStatus = state.controller ? progressText() : state.probeError || (hasLive
      ? `Probe #${state.probeRuns} · ${liveResultCount}/${baseEntries.length} worlds timed live`
      : 'Baseline from tools/bench-all-xr.mjs');

    const html = `<div class="wbc-root" data-wbc-root data-wbc-metric="${escapeHtml(state.metric)}" data-wbc-filter="${escapeHtml(state.filter)}" data-wbc-live="${hasLive ? 'true' : 'false'}" data-wbc-engine="${usingDataset ? 'blood-xr-0.0.28' : 'custom'}">
  <header class="wbc-head">
    <div class="wbc-head-copy">
      <span class="wbc-kicker">Blood XR 0.0.28 · ${baseEntries.length} compiled WASM XR worlds</span>
      <h2 class="wbc-title">Compiled WASM <span class="wbc-title-accent">Benchmark Atlas</span></h2>
      <p class="wbc-lede">Measure compiled world updates with a simulated headset and two tracked hands. Rendering, display latency and hardware tracking are excluded.</p>
    </div>
    <div class="wbc-summary" aria-label="Fleet benchmark summary">${renderSummaryChips(summary, baseEntries.length)}</div>
  </header>
  <section class="wbc-controls" aria-label="Benchmark chart controls">
    <div class="wbc-control-group">
      <span class="wbc-control-label">Metric</span>
      <div class="wbc-pill-row" role="group" aria-label="Metric switcher">${renderMetricButtons(state)}</div>
    </div>
    <div class="wbc-control-group">
      <span class="wbc-control-label">Refresh filter</span>
      <div class="wbc-pill-row" role="group" aria-label="Refresh rate filter">${renderFilterButtons(state, baseEntries.length)}</div>
    </div>
    <div class="wbc-control-group">
      <span class="wbc-control-label">Sort &amp; live probe</span>
      <div class="wbc-pill-row">
        <button type="button" class="wbc-pill wbc-sort-btn" data-wbc-action="sort" data-sort-direction="${state.sortAscending ? 'asc' : 'desc'}" aria-pressed="${state.sortAscending ? 'true' : 'false'}" title="Toggle sort direction">Sort: ${state.sortAscending ? 'Ascending ↑' : 'Descending ↓'}</button>
        <button type="button" class="wbc-probe-btn" data-wbc-action="${state.controller ? 'cancel' : 'probe'}">${state.controller ? 'Cancel timing' : 'Run WASM on this device'}</button>
        ${hasLive && !state.controller ? '<button type="button" class="wbc-pill" data-wbc-action="baseline">Show baseline</button>' : ''}
      </div>
      <p class="wbc-probe-status" role="status" data-wbc-probe-status>${escapeHtml(probeStatus)}</p>
    </div>
  </section>
  <div class="wbc-detail" data-wbc-detail>${buildDetailCardHtml(focusEntry, state)}</div>
  <div class="wbc-panels">${panelOrder.map((key) => panels[key]).join('')}</div>
  <p class="wbc-footnote">Each world warms up for 120 frames. A pass requires p99 within half the target budget, mean within budget and no extra WASM memory pages. Select a world for timings and sizes.</p>
</div>`;

    const focused = doc?.activeElement;
    const key = focused && target.contains?.(focused) ? focusKey(focused) : null;
    target.innerHTML = html;
    if (key) {
      const controls = target.querySelectorAll('button, [role="button"]');
      const replacement = [...controls].find(control => focusKey(control) === key);
      replacement?.focus({ preventScroll: true });
    }
  }

  function updateDetailOnly() {
    if (state.destroyed) return;
    const host = target.querySelector('[data-wbc-detail]');
    if (!host) return;
    const focusId =
      state.hoveredId && baseById.has(state.hoveredId)
        ? state.hoveredId
        : state.selectedId && baseById.has(state.selectedId)
          ? state.selectedId
          : String(baseEntries[0]?.id ?? '');
    host.innerHTML = buildDetailCardHtml(mergedEntryById(focusId), state);
  }

  function setMetric(metric) {
    const normalized = normalizeMetricId(metric);
    if (!normalized) throw new RangeError(`Unknown benchmark metric: ${metric}`);
    if (state.destroyed) return false;
    state.metric = normalized;
    render();
    return true;
  }

  function setFilter(filter) {
    const normalized = normalizeFilterId(filter);
    if (!normalized) throw new RangeError(`Unknown benchmark filter: ${filter}`);
    if (state.destroyed) return false;
    state.filter = normalized;
    const activeMetric = metricDef(state.metric);
    const visibleIds = sortBenchmarkEntries(
      filterBenchmarkEntries(baseEntries, normalized),
      activeMetric.sortKey,
      state.sortAscending ? 'asc' : 'desc',
    ).map((entry) => String(entry.id));
    if (!visibleIds.includes(String(state.selectedId))) {
      state.selectedId = visibleIds[0] || state.selectedId;
    }
    if (state.hoveredId && !visibleIds.includes(String(state.hoveredId))) {
      state.hoveredId = null;
    }
    render();
    return true;
  }

  function selectWorld(id) {
    if (state.destroyed) return false;
    if (typeof id !== 'string' || !baseById.has(id)) return false;
    state.selectedId = id;
    state.hoveredId = null;
    render();
    return true;
  }

  let probeJob = null;
  let activeRun = null;

  function finishRun(run) {
    if (!run) return false;
    clearTimeout(run.timer);
    if (activeRun !== run) return false;
    activeRun = null;
    state.controller = null;
    probeJob = null;
    return true;
  }

  function cancelProbe(message = '') {
    const run = activeRun;
    if (!run) return false;
    finishRun(run);
    if (message) state.probeError = message;
    run.controller.abort();
    if (!state.destroyed) render();
    return true;
  }

  function runProbe() {
    if (state.destroyed) return Promise.resolve([]);
    if (probeJob) return probeJob;
    if (pageIsHidden(doc)) {
      state.probeError = 'Timing needs a visible page. Show this tab and run the probe again.';
      render();
      return Promise.resolve([]);
    }
    const controller = new AbortController();
    const { signal } = controller;
    const run = { controller, timer: null };
    activeRun = run;
    state.controller = controller;
    state.completed = 0;
    state.probeError = '';
    const timer = setTimeout(() => {
      if (activeRun !== run) return;
      controller.abort(new Error('The timing probe timed out.'));
    }, 60000);
    run.timer = timer;
    const onProgress = completed => {
      if (state.destroyed || signal.aborted || activeRun !== run) return;
      state.completed = completed;
      const status = target.querySelector('[data-wbc-probe-status]');
      if (status) status.textContent = progressText();
    };
    const job = runLiveTimingProbe(baseEntries, { ...opts.probe, signal, onProgress })
      .then(results => {
        if (state.destroyed || signal.aborted || activeRun !== run) return [];
        state.liveById = new Map(results.map(item => [String(item.id), { ...item }]));
        state.probeRuns++;
        state.lastProbe = { runs: state.probeRuns, worlds: results.length, measured: results.length };
        return results;
      })
      .catch(error => {
        if (state.destroyed || activeRun !== run) return [];
        if (error?.name !== 'AbortError') {
          const detail = error?.message || String(error);
          state.probeError = `Timing stopped. ${detail} Previous measurements are unchanged.`;
        }
        return [];
      })
      .then(results => {
        const current = finishRun(run);
        if (!current || state.destroyed) return [];
        render();
        if (results.length && typeof opts.onProbe === 'function') {
          try {
            opts.onProbe(results, getState());
          } catch {
            /* The chart is independent of optional observers. */
          }
        }
        return results;
      });
    probeJob = job;
    render();
    return probeJob;
  }

  function progressText() {
    return `Timing compiled worlds · ${state.completed}/${baseEntries.length} complete`;
  }

  function getState() {
    const visible = state.destroyed ? [] : getVisibleEntries();
    const live = state.liveById
      ? Object.fromEntries([...state.liveById.entries()].map(([id, item]) => [id, { ...item }]))
      : null;
    return {
      metric: state.metric,
      filter: state.filter,
      sortAscending: state.sortAscending,
      selectedId: state.selectedId,
      hoveredId: state.hoveredId,
      visibleIds: visible.map((entry) => String(entry.id)),
      visibleCount: visible.length,
      totalCount: baseEntries.length,
      live,
      probing: Boolean(state.controller),
      probeRuns: state.probeRuns,
      lastProbe: state.lastProbe
        ? {
            runs: state.lastProbe.runs,
            worlds: state.lastProbe.worlds,
            measured: state.lastProbe.measured,
          }
        : null,
      summary: computeFleetSummary(state.liveById ? getMergedEntries() : baseEntries),
      destroyed: state.destroyed,
    };
  }

  function destroy() {
    if (state.destroyed) return;
    state.destroyed = true;
    const controller = state.controller;
    finishRun(activeRun);
    controller?.abort();
    if (doc && typeof doc.removeEventListener === 'function') {
      doc.removeEventListener('visibilitychange', onVisibilityChange);
    }
    observer?.disconnect();
    for (const [type, handler] of listeners) {
      if (typeof target.removeEventListener === 'function') {
        target.removeEventListener(type, handler);
      }
    }
    listeners.length = 0;
    target.innerHTML = '';
  }

  const onClick = (event) => {
    if (state.destroyed) return;
    const actionEl = findDataTarget(event?.target, 'data-wbc-action');
    if (actionEl) {
      const action = actionEl.getAttribute('data-wbc-action');
      if (action === 'metric') {
        const metric = actionEl.getAttribute('data-wbc-metric');
        if (metric && normalizeMetricId(metric)) setMetric(metric);
        return;
      }
      if (action === 'filter') {
        const filter = actionEl.getAttribute('data-wbc-filter');
        if (filter && normalizeFilterId(filter)) setFilter(filter);
        return;
      }
      if (action === 'sort') {
        state.sortAscending = !state.sortAscending;
        render();
        return;
      }
      if (action === 'cancel') {
        cancelProbe('Timing cancelled. Previous measurements are unchanged.');
        return;
      }
      if (action === 'baseline' && !state.controller) {
        state.liveById = null;
        state.probeError = '';
        render();
        return;
      }
      if (action === 'probe') {
        runProbe();
        return;
      }
    }
    const worldEl = findDataTarget(event?.target, 'data-world-id');
    if (worldEl) {
      const id = worldEl.getAttribute('data-world-id');
      if (id) selectWorld(id);
    }
  };

  const onMouseOver = (event) => {
    if (state.destroyed) return;
    const worldEl = findDataTarget(event?.target, 'data-world-id');
    if (!worldEl) return;
    const id = worldEl.getAttribute('data-world-id');
    if (!id || !baseById.has(id) || id === state.hoveredId) return;
    state.hoveredId = id;
    updateDetailOnly();
  };

  const onFocusIn = (event) => {
    if (state.destroyed) return;
    const worldEl = findDataTarget(event?.target, 'data-world-id');
    if (!worldEl) return;
    const id = worldEl.getAttribute('data-world-id');
    if (!id || !baseById.has(id) || id === state.hoveredId) return;
    state.hoveredId = id;
    updateDetailOnly();
  };

  const onMouseLeave = () => {
    if (state.destroyed) return;
    if (state.hoveredId === null) return;
    state.hoveredId = null;
    updateDetailOnly();
  };

  const listen = (type, handler) => {
    if (typeof target.addEventListener === 'function') {
      target.addEventListener(type, handler);
      listeners.push([type, handler]);
    }
  };
  const onVisibilityChange = () => {
    if (state.destroyed || !pageIsHidden(doc)) return;
    cancelProbe('Timing stopped because the page was hidden. Previous measurements are unchanged.');
  };
  if (doc && typeof doc.addEventListener === 'function') {
    doc.addEventListener('visibilitychange', onVisibilityChange);
  }

  listen('click', onClick);
  listen('keydown', event => {
    if (event.key !== 'Enter' && event.key !== ' ') return;
    const bar = findDataTarget(event.target, 'data-world-id');
    if (bar?.getAttribute('role') !== 'button') return;
    event.preventDefault();
    selectWorld(bar.getAttribute('data-world-id'));
  });
  listen('mouseover', onMouseOver);
  listen('focusin', onFocusIn);
  listen('mouseleave', onMouseLeave);

  render();
  observer?.observe(target);

  const api = {
    setMetric,
    setFilter,
    selectWorld,
    getState,
    destroy,
    runProbe,
    refresh: render,
  };
  return api;
}

export default mountWasmBenchCharts;
