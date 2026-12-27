// Video capture spec 49 — 120Hz Frame Pacer & SIMD Profiler Lab.
// Mounts the interactive 120 Hz Performance Profiler Lab (site/js/perf-profiler-lab.js)
// and drives its real controls for 3.5 s @ 12 fps:
//   • Panel refresh tier: 72 Hz Power Saver → 90 Hz Command Center → 120 Hz Hyper Gaming
//   • Toggles SIMD 4-Wide Culler OFF/ON and Foveated Rendering OFF/ON
//   • Fires the 14 ms GPU spike so the Adaptive DPR Governor downshifts (0.875×)
//     and recovers back to 1.000× in 4 frames on the 60-frame history sparkline.

const CLIP_CSS = `
  html, body {
    height: 100% !important;
    overflow: hidden !important;
    margin: 0 !important;
    padding: 0 !important;
    background: #04060c !important;
  }
  #studio-stage {
    width: 1280px !important;
    height: 720px !important;
    margin: 0 !important;
    padding: 0 !important;
    overflow: hidden !important;
  }
  #studio-stage .ppl {
    width: 1280px !important;
    height: 720px !important;
    margin: 0 !important;
    padding: 10px 18px 10px !important;
    border: 0 !important;
    border-radius: 0 !important;
    gap: 8px !important;
    grid-template-rows: auto auto minmax(0, 1fr) !important;
    background:
      radial-gradient(circle at 10% -8%, rgba(255, 92, 122, 0.17), transparent 44%),
      radial-gradient(circle at 92% 4%, rgba(79, 216, 255, 0.15), transparent 42%),
      linear-gradient(160deg, rgba(11, 14, 24, 0.98), #04050a) !important;
    font-family: Inter, ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif !important;
    overflow: hidden !important;
    box-shadow: none !important;
  }
  #studio-stage .ppl *,
  #studio-stage .ppl *::before,
  #studio-stage .ppl *::after {
    box-sizing: border-box !important;
    transition: none !important;
    animation: none !important;
  }

  /* Header */
  #studio-stage .ppl-header {
    align-items: center !important;
    flex-wrap: nowrap !important;
    gap: 10px !important;
  }
  #studio-stage .ppl-header > div:first-child { min-width: 0; flex: 1 1 auto; }
  #studio-stage .ppl-title {
    font-size: 21px !important;
    line-height: 1.1 !important;
    margin: 0 !important;
    letter-spacing: 0.005em !important;
    color: #f4f8ff !important;
    white-space: nowrap;
  }
  #studio-stage .ppl-sub {
    font-size: 10.5px !important;
    line-height: 1.3 !important;
    margin: 3px 0 0 !important;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    color: #8fa2c0 !important;
  }
  #studio-stage .ppl-badge {
    flex: none;
    min-width: 108px;
    justify-content: center;
    font-size: 12px !important;
    padding: 5px 13px !important;
    border-width: 1.5px !important;
    border-radius: 9px !important;
    letter-spacing: 0.11em !important;
    background: rgba(5, 8, 15, 0.85) !important;
    box-shadow: 0 0 18px -8px currentColor;
  }

  /* Main controls + telemetry grid */
  #studio-stage .ppl-grid {
    grid-template-columns: 456px minmax(0, 1fr) !important;
    gap: 12px !important;
    align-items: stretch !important;
  }
  #studio-stage .ppl-panel {
    padding: 8px 12px 9px !important;
    border-radius: 13px !important;
    gap: 6px !important;
    background: linear-gradient(180deg, rgba(14, 18, 30, 0.8), rgba(7, 10, 18, 0.86)) !important;
    border: 1px solid rgba(150, 195, 255, 0.15) !important;
    box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.04) !important;
  }
  #studio-stage .ppl-panel h3 {
    font-size: 9.5px !important;
    line-height: 1.2 !important;
    letter-spacing: 0.16em !important;
    color: #5fd4ff !important;
  }
  #studio-stage .ppl-control {
    gap: 2px !important;
    font-size: 10.5px !important;
    line-height: 1.2 !important;
    color: #93a4c0 !important;
  }
  #studio-stage .ppl-control span strong { color: #eaf2ff; }
  #studio-stage .ppl-control select {
    height: 28px !important;
    padding: 3px 8px !important;
    font-size: 12px !important;
    border-radius: 8px !important;
    background: rgba(5, 8, 15, 0.92) !important;
    color: #eef4ff !important;
  }
  #studio-stage .ppl-control input[type="range"] { height: 15px !important; margin: 0 !important; }
  #studio-stage .ppl-toggles { gap: 5px !important; }
  #studio-stage .ppl-toggle {
    padding: 4px 9px !important;
    font-size: 11.5px !important;
    line-height: 1.15 !important;
    border-radius: 8px !important;
    background: rgba(255, 255, 255, 0.03) !important;
  }
  #studio-stage .ppl-toggle small {
    font-size: 8.5px !important;
    line-height: 1.2 !important;
    margin-top: 1px !important;
  }
  #studio-stage .ppl-toggle input { width: 14px !important; height: 14px !important; flex: none; }
  #studio-stage .ppl-spike-btn {
    padding: 7px 11px !important;
    font-size: 12px !important;
    line-height: 1.15 !important;
    border-radius: 9px !important;
  }
  #studio-stage .ppl-note {
    font-size: 9.5px !important;
    line-height: 1.25 !important;
    min-height: 12px !important;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    color: #9fb0ca !important;
  }

  /* Telemetry metrics + stage rows */
  #studio-stage .ppl-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr)) !important;
    gap: 5px !important;
  }
  #studio-stage .ppl-metric {
    padding: 5px 9px !important;
    border-radius: 9px !important;
    gap: 1px !important;
    background: rgba(4, 6, 12, 0.66) !important;
    border: 1px solid rgba(255, 255, 255, 0.07) !important;
  }
  #studio-stage .ppl-metric-label {
    font-size: 8px !important;
    line-height: 1.15 !important;
    letter-spacing: 0.12em !important;
  }
  #studio-stage .ppl-metric-value { font-size: 14px !important; line-height: 1.2 !important; }
  #studio-stage .ppl-stage-list { gap: 2px !important; }
  #studio-stage .ppl-stage-row {
    font-size: 11.5px !important;
    line-height: 1.25 !important;
    padding: 1px 0 !important;
  }
  #studio-stage .ppl-dot { width: 7px !important; height: 7px !important; }

  /* Flamebar + 60-frame sparkline workspace */
  #studio-stage .ppl-workspace {
    grid-template-columns: 1fr !important;
    grid-template-rows: minmax(0, 1fr) minmax(0, 1fr) !important;
    gap: 8px !important;
    min-height: 0 !important;
  }
  #studio-stage .ppl-workspace .ppl-panel {
    display: flex !important;
    flex-direction: column !important;
    min-height: 0 !important;
    padding: 7px 12px 8px !important;
    gap: 5px !important;
    justify-content: center !important;
  }
  #studio-stage .ppl-flame,
  #studio-stage .ppl-spark {
    flex: 0 0 auto !important;
    min-height: 0 !important;
    width: 100% !important;
    background: rgba(4, 6, 12, 0.6) !important;
    border: 1px solid rgba(255, 255, 255, 0.06) !important;
    border-radius: 9px !important;
    overflow: hidden !important;
  }
  #studio-stage .ppl-flame-svg,
  #studio-stage .ppl-spark-svg {
    display: block !important;
    width: 100% !important;
    height: auto !important;
  }
  #studio-stage .ppl-legend {
    font-size: 9px !important;
    line-height: 1.15 !important;
    gap: 4px 12px !important;
  }
  #studio-stage .ppl-legend-item { gap: 4px !important; }
`;

export default {
  id: '49-lab-perf-profiler',
  title: '120Hz Frame Pacer & SIMD Profiler Lab',
  category: 'Developer',
  summary:
    'Interactive 8.33ms frame flamebar, C++20 4-wide SIMD culling, 32-PPD foveation, and Adaptive DPR spike recovery.',
  path: '/__studio.html?title=Perf+Profiler+Lab',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 700,
  posterFrameIndex: 37,
  mountLab: {
    modulePath: './js/perf-profiler-lab.js',
    exportName: 'mountPerfProfilerLab',
    options: {},
  },
  setupScript: `
    const host = document.getElementById('studio-stage');
    if (!host) throw new Error('Missing #studio-stage');
    const root = host.querySelector('[data-ppl-root]');
    if (!root) throw new Error('Perf Profiler Lab did not mount');

    if (!document.getElementById('ppl49-clip-style')) {
      const style = document.createElement('style');
      style.id = 'ppl49-clip-style';
      style.textContent = ${JSON.stringify(CLIP_CSS)};
      document.head.appendChild(style);
    }

    window.__ppl49Fx = { flashes: [] };
    host.scrollTop = 0;
    host.scrollLeft = 0;
    window.scrollTo(0, 0);
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `(t, frame, total) => {
    const host = document.getElementById('studio-stage');
    const ctrl = window.__studioController;
    if (!host || !ctrl) return;
    const fx = window.__ppl49Fx || (window.__ppl49Fx = { flashes: [] });

    // Expire transient capture-only control glows.
    for (let i = fx.flashes.length - 1; i >= 0; i -= 1) {
      const item = fx.flashes[i];
      if (frame > item.end) {
        if (item.el && item.el.style) {
          item.el.style.boxShadow = item.prevBoxShadow || '';
        }
        fx.flashes.splice(i, 1);
      }
    }
    const flash = (el, color, frames, inner) => {
      if (!el || !el.style) return;
      const prev = el.style.boxShadow || '';
      el.style.boxShadow =
        '0 0 0 1.5px ' + color + ', 0 0 22px ' + color + (inner ? ', inset 0 0 20px ' + color : '');
      fx.flashes.push({ el, end: frame + frames, prevBoxShadow: prev });
    };

    const hzSelect = host.querySelector('[data-ppl-hz]');
    const simd = host.querySelector('[data-ppl-simd]');
    const foveated = host.querySelector('[data-ppl-foveated]');
    const spikeBtn = host.querySelector('[data-ppl-spike]');

    const setHz = (hz) => {
      if (!hzSelect || hzSelect.value === String(hz)) return;
      hzSelect.value = String(hz);
      hzSelect.dispatchEvent(new Event('change', { bubbles: true }));
      flash(hzSelect.closest('.ppl-control') || hzSelect, 'rgba(79,216,255,0.85)', 3, false);
    };
    const setToggle = (input, enabled, color) => {
      if (!input || input.checked === enabled) return;
      input.checked = enabled;
      input.dispatchEvent(new Event('change', { bubbles: true }));
      flash(input.closest('.ppl-toggle'), color, 3, true);
    };

    // 0–6:   72 Hz Power Saver
    if (frame === 0) setHz(72);
    // 7–12:  90 Hz Command Center
    if (frame === 7) setHz(90);
    // 13–17: SIMD 4-wide culler OFF → cull stage ~3.6× heavier
    if (frame === 13) setToggle(simd, false, 'rgba(255,92,122,0.82)');
    // 18–22: Foveated rendering OFF → peripheral trim removed
    if (frame === 18) setToggle(foveated, false, 'rgba(255,92,122,0.82)');
    // 23–26: 120 Hz Hyper Gaming (8.33 ms budget) → TIGHT headroom
    if (frame === 23) setHz(120);
    // 27–30: SIMD 4-wide culler ON → cull stage drops back down
    if (frame === 27) setToggle(simd, true, 'rgba(63,200,255,0.85)');
    // 31–34: Foveated rendering ON → locked with wide headroom
    if (frame === 31) setToggle(foveated, true, 'rgba(107,255,176,0.85)');
    // 35+:   Fire the 14 ms GPU spike → DPR 1.000× → 0.875× → 1.000× recovery
    if (frame === 35 && spikeBtn) {
      spikeBtn.click();
      flash(spikeBtn, 'rgba(255,92,122,0.95)', 6, true);
    }

    const note = host.querySelector('[data-ppl-spike-note]');
    if (note) {
      const spikeNote = /^Spike/.test(note.textContent || '');
      note.style.color = spikeNote ? '#ffb3c4' : '';
      note.style.fontWeight = spikeNote ? '600' : '';
    }
  }`,
};
