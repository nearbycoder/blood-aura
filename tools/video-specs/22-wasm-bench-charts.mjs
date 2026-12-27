// Video capture spec 22 — 9-World WASM Performance & Zero-Leak Benchmarks.
// Mounts the interactive SVG benchmark atlas (site/js/wasm-bench-charts.js) and
// cycles the metric pills p99 -> mean -> gzip -> headroom while firing the live
// in-browser timing probe at frames 6, 16, 26 and 34.

const CLIP_CSS = `
  html, body {
    height: 100% !important;
    overflow: hidden !important;
    margin: 0 !important;
    padding: 0 !important;
    background:
      radial-gradient(circle at 20% 0%, rgba(220, 38, 38, 0.16), transparent 45%),
      radial-gradient(circle at 85% 15%, rgba(56, 189, 248, 0.13), transparent 45%),
      #05070d !important;
  }
  #studio-stage {
    width: 1280px !important;
    height: 720px !important;
    margin: 0 !important;
    padding: 0 !important;
  }
  #studio-stage .wbc-root {
    height: 720px !important;
    width: 1280px !important;
    margin: 0 !important;
    padding: 12px 18px !important;
    border: 0 !important;
    border-radius: 0 !important;
    overflow: hidden !important;
    display: grid !important;
    grid-template-columns: 356px minmax(0, 1fr) !important;
    grid-template-rows: auto auto minmax(0, 1fr) auto !important;
    column-gap: 12px !important;
    row-gap: 8px !important;
    box-sizing: border-box !important;
  }
  #studio-stage .wbc-root *,
  #studio-stage .wbc-root *::before,
  #studio-stage .wbc-root *::after {
    transition: none !important;
    animation: none !important;
    box-sizing: border-box !important;
  }

  /* Header */
  #studio-stage .wbc-root .wbc-head {
    grid-column: 1 / -1;
    grid-row: 1;
    margin: 0 !important;
    gap: 12px !important;
    align-items: center !important;
    flex-wrap: nowrap !important;
  }
  #studio-stage .wbc-root .wbc-head-copy {
    flex: 1 1 auto !important;
    min-width: 0 !important;
  }
  #studio-stage .wbc-root .wbc-kicker {
    font-size: 9px !important;
    letter-spacing: 0.12em !important;
    gap: 6px !important;
  }
  #studio-stage .wbc-root .wbc-title {
    margin: 3px 0 2px !important;
    font-size: 24px !important;
    line-height: 1.05 !important;
  }
  #studio-stage .wbc-root .wbc-lede {
    font-size: 11px !important;
    line-height: 1.35 !important;
    max-width: 68ch !important;
    display: -webkit-box !important;
    -webkit-line-clamp: 2 !important;
    -webkit-box-orient: vertical !important;
    overflow: hidden !important;
  }
  #studio-stage .wbc-root .wbc-summary {
    flex: 0 0 590px !important;
    max-width: 590px !important;
    grid-template-columns: repeat(4, minmax(0, 1fr)) !important;
    gap: 5px !important;
  }
  #studio-stage .wbc-root .wbc-chip {
    padding: 4px 7px !important;
    gap: 1px !important;
    border-radius: 9px !important;
    min-width: 0 !important;
  }
  #studio-stage .wbc-root .wbc-chip-label {
    font-size: 7.5px !important;
    line-height: 1.2 !important;
  }
  #studio-stage .wbc-root .wbc-chip-value {
    font-size: 9.5px !important;
    line-height: 1.25 !important;
  }

  /* Controls */
  #studio-stage .wbc-root .wbc-controls {
    grid-column: 1 / -1;
    grid-row: 2;
    margin: 0 !important;
    padding: 7px 11px !important;
    gap: 6px 16px !important;
    align-items: center !important;
    flex-wrap: nowrap !important;
    border-radius: 13px !important;
  }
  #studio-stage .wbc-root .wbc-control-group {
    gap: 3px !important;
  }
  #studio-stage .wbc-root .wbc-control-label {
    font-size: 8px !important;
    line-height: 1.2 !important;
    letter-spacing: 0.1em !important;
  }
  #studio-stage .wbc-root .wbc-pill-row {
    gap: 4px !important;
  }
  #studio-stage .wbc-root .wbc-pill,
  #studio-stage .wbc-root .wbc-probe-btn {
    padding: 4px 9px !important;
    font-size: 9.5px !important;
    line-height: 1.2 !important;
    border-radius: 999px !important;
  }
  #studio-stage .wbc-root .wbc-probe-status {
    font-size: 8.5px !important;
    line-height: 1.2 !important;
    margin-top: 1px !important;
  }

  /* Detail card (left rail) */
  #studio-stage .wbc-root .wbc-detail {
    grid-column: 1;
    grid-row: 3;
    margin: 0 !important;
    min-height: 0 !important;
  }
  #studio-stage .wbc-root .wbc-detail-card {
    height: 100% !important;
    padding: 11px 12px !important;
    border-radius: 15px !important;
    display: flex !important;
    flex-direction: column !important;
    overflow: hidden !important;
  }
  #studio-stage .wbc-root .wbc-detail-head {
    margin-bottom: 7px !important;
    gap: 6px 8px !important;
    align-items: flex-start !important;
  }
  #studio-stage .wbc-root .wbc-detail-kicker {
    font-size: 8.5px !important;
  }
  #studio-stage .wbc-root .wbc-detail-title {
    margin: 2px 0 1px !important;
    font-size: 18px !important;
    line-height: 1.12 !important;
  }
  #studio-stage .wbc-root .wbc-detail-id {
    font-size: 9px !important;
  }
  #studio-stage .wbc-root .wbc-detail-badges {
    display: flex !important;
    flex-direction: column !important;
    align-items: flex-end !important;
    gap: 4px !important;
  }
  #studio-stage .wbc-root .wbc-verdict {
    padding: 3px 7px !important;
    font-size: 8.5px !important;
  }
  #studio-stage .wbc-root .wbc-live-badge {
    padding: 2px 6px !important;
    font-size: 8px !important;
  }
  #studio-stage .wbc-root .wbc-live-banner {
    margin: 0 0 7px !important;
    padding: 5px 7px !important;
    font-size: 9px !important;
    line-height: 1.3 !important;
    border-radius: 8px !important;
  }
  #studio-stage .wbc-root .wbc-detail-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr)) !important;
    gap: 5px !important;
    flex: 0 0 auto !important;
  }
  #studio-stage .wbc-root .wbc-detail-stat {
    padding: 6px 8px !important;
    border-radius: 9px !important;
    min-width: 0 !important;
  }
  #studio-stage .wbc-root .wbc-detail-stat dt {
    font-size: 8px !important;
    line-height: 1.2 !important;
  }
  #studio-stage .wbc-root .wbc-detail-stat dd {
    margin: 2px 0 1px !important;
    font-size: 14px !important;
    line-height: 1.15 !important;
  }
  #studio-stage .wbc-root .wbc-detail-stat small {
    font-size: 8px !important;
    line-height: 1.2 !important;
  }

  /* Primary chart panel (right) */
  #studio-stage .wbc-root .wbc-panels {
    grid-column: 2;
    grid-row: 3;
    display: block !important;
    position: relative !important;
    min-width: 0 !important;
    min-height: 0 !important;
  }
  #studio-stage .wbc-root .wbc-panel {
    display: none !important;
    height: 100% !important;
    padding: 9px 12px 10px !important;
    border-radius: 15px !important;
    overflow: hidden !important;
  }
  #studio-stage .wbc-root .wbc-panel.is-primary {
    display: flex !important;
    flex-direction: column !important;
  }
  #studio-stage .wbc-root .wbc-panel-head {
    margin-bottom: 5px !important;
    gap: 2px 12px !important;
    flex: 0 0 auto !important;
    align-items: center !important;
  }
  #studio-stage .wbc-root .wbc-panel-title {
    font-size: 15px !important;
    line-height: 1.2 !important;
  }
  #studio-stage .wbc-root .wbc-panel-sub {
    margin-top: 1px !important;
    font-size: 9.5px !important;
    line-height: 1.25 !important;
  }
  #studio-stage .wbc-root .wbc-panel-tag {
    font-size: 8.5px !important;
    padding: 2px 6px !important;
  }
  #studio-stage .wbc-root .wbc-svg {
    width: 100% !important;
    height: auto !important;
    max-height: 452px !important;
    border-radius: 12px !important;
  }
  #studio-stage .wbc-root .wbc-table-wrap {
    flex: 1 1 auto !important;
    min-height: 0 !important;
    overflow: hidden !important;
    border-radius: 11px !important;
  }
  #studio-stage .wbc-root .wbc-table {
    min-width: 0 !important;
    width: 100% !important;
    font-size: 10.5px !important;
  }
  #studio-stage .wbc-root .wbc-table-caption {
    padding: 5px 9px !important;
    font-size: 9px !important;
    line-height: 1.25 !important;
  }
  #studio-stage .wbc-root .wbc-table th,
  #studio-stage .wbc-root .wbc-table td {
    padding: 5px 8px !important;
  }
  #studio-stage .wbc-root .wbc-table thead th {
    font-size: 8px !important;
    padding: 5px 8px !important;
  }
  #studio-stage .wbc-root .wbc-table-name {
    font-size: 10.5px !important;
    line-height: 1.2 !important;
  }
  #studio-stage .wbc-root .wbc-table-id {
    font-size: 8px !important;
    line-height: 1.2 !important;
  }
  #studio-stage .wbc-root .wbc-hz-badge {
    padding: 1px 6px !important;
    font-size: 8.5px !important;
  }
  #studio-stage .wbc-root .wbc-pct-sub {
    font-size: 7.5px !important;
  }
  #studio-stage .wbc-root .wbc-headroom-pill {
    padding: 1px 6px !important;
    font-size: 8.5px !important;
  }
  #studio-stage .wbc-root .wbc-table-verdict {
    font-size: 8.5px !important;
  }
  #studio-stage .wbc-root .wbc-table-note {
    margin: 6px 2px 0 !important;
    font-size: 9px !important;
    line-height: 1.3 !important;
  }

  /* Footnote */
  #studio-stage .wbc-root .wbc-footnote {
    grid-column: 1 / -1;
    grid-row: 4;
    margin: 0 !important;
    font-size: 8.5px !important;
    line-height: 1.2 !important;
    white-space: nowrap !important;
    overflow: hidden !important;
    text-overflow: ellipsis !important;
  }
`;

export default {
  id: '22-wasm-bench-charts',
  title: '9-World WASM Performance & Zero-Leak Benchmarks',
  category: 'Blood XR Worlds',
  summary:
    'Interactive SVG frame-time p99, gzip footprint, and 120Hz headroom telemetry across all 9 WASMs.',
  path: '/__studio.html?title=WASM+Benchmarks',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 37,
  mountLab: {
    modulePath: './js/wasm-bench-charts.js',
    exportName: 'mountWasmBenchCharts',
    options: {},
  },
  setupScript: `
    const styleId = 'clip-fit-22-wasm-bench-charts';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = ${JSON.stringify(CLIP_CSS)};
      document.head.appendChild(style);
    }
    const stage = document.getElementById('studio-stage');
    if (stage) {
      stage.scrollTop = 0;
      stage.scrollLeft = 0;
    }
    window.scrollTo(0, 0);
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `async (t, frame, total) => {
    const controller = window.__studioController;
    const stage = document.getElementById('studio-stage') || document;
    if (!controller) return;

    const metricAtFrame = {
      6: 'p99Us',
      16: 'meanUs',
      26: 'gzipKb',
      34: 'headroom',
    };

    const metric = metricAtFrame[frame];
    if (metric) {
      let switched = false;
      if (typeof controller.setMetric === 'function') {
        try {
          switched = Boolean(controller.setMetric(metric));
        } catch {
          switched = false;
        }
      }
      if (!switched) {
        const pill = stage.querySelector('[data-wbc-action="metric"][data-wbc-metric="' + metric + '"]');
        if (pill && typeof pill.click === 'function') pill.click();
      }

      // Trigger the live in-browser timing probe button after the re-render.
      let probed = false;
      if (typeof controller.runProbe === 'function') {
        try {
          controller.runProbe();
          probed = true;
        } catch {
          probed = false;
        }
      }
      if (!probed) {
        const probeBtn = stage.querySelector('[data-wbc-action="probe"]');
        if (probeBtn && typeof probeBtn.click === 'function') probeBtn.click();
      }
    }

    // Frame 40 — sweep selection to Aura Cyber Deck to show row highlight + detail refresh.
    if (frame === 40 && typeof controller.selectWorld === 'function') {
      controller.selectWorld('aura-cyberdeck');
    }
  }`,
};
