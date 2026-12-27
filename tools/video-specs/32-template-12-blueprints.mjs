// Video capture spec 32 — 12 Spatial Workspace Blueprints & FOV Mini-Maps.
// Mounts the interactive template gallery and steps through category filters,
// blueprint detail cards (70° FOV schematics + power budget) and the canonical
// AuraCommand protocol JSON preview modal inside #studio-stage.

export default {
  id: '32-template-12-blueprints',
  title: '12 Spatial Workspace Blueprints & FOV Mini-Maps',
  category: 'Productivity',
  summary: 'One-click curved 6DoF workspace presets with live 70° FOV schematics and battery estimates.',
  path: '/__studio.html?title=Workspace+Blueprints',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 28,
  mountLab: {
    modulePath: './js/template-gallery.js',
    exportName: 'mountTemplateGallery',
    options: {},
  },
  setupScript: `
    const styleId = 'clip-fit-32-template-12-blueprints';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { overflow-x: hidden !important; }
        #studio-stage { width: 1240px !important; margin: 12px auto 0 !important; padding: 0 !important; }
        .tg-shell { padding: 16px 18px 18px !important; border-radius: 18px !important; }
        .tg-head { margin-bottom: 10px !important; align-items: center !important; gap: 10px !important; }
        .tg-kicker { margin-bottom: 4px !important; }
        .tg-title { font-size: 24px !important; }
        .tg-sub { margin: 4px 0 0 !important; font-size: 12px !important; max-width: 78ch !important; }
        .tg-stats { gap: 6px !important; }
        .tg-stat { padding: 5px 9px !important; font-size: 10px !important; }
        .tg-controls { margin-bottom: 10px !important; gap: 8px !important; }
        .tg-pill { padding: 6px 10px !important; font-size: 11px !important; }
        .tg-input { min-width: 200px !important; padding: 7px 10px 7px 30px !important; font-size: 12px !important; }
        .tg-select { padding: 7px 24px 7px 10px !important; font-size: 12px !important; }
        .tg-grid { grid-template-columns: repeat(4, minmax(0, 1fr)) !important; gap: 10px !important; margin-bottom: 12px !important; }
        .tg-card { padding: 10px !important; gap: 7px !important; border-radius: 13px !important; }
        .tg-card-mini { border-radius: 9px !important; }
        .tg-card-title { font-size: 13px !important; }
        .tg-card-meta { gap: 4px !important; }
        .tg-chip { font-size: 9.5px !important; padding: 2px 5px !important; }
        .tg-btn-sm { padding: 5px 7px !important; font-size: 10px !important; }
        .tg-detail { padding: 16px !important; border-radius: 16px !important; }
        .tg-detail-title { font-size: 22px !important; }
        .tg-detail-body { grid-template-columns: minmax(220px, 380px) minmax(0, 1fr) !important; }
        .tg-panel-table td { padding: 6px 8px !important; }
      \`;
      document.head.appendChild(style);
    }
    window.__tgScrollAnim = null;
    window.scrollTo(0, 0);
  `,
  stepScript: `(t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;

    const clickInStage = (selector) => {
      const el = stage.querySelector(selector);
      if (el && typeof el.click === 'function') {
        el.click();
        return true;
      }
      return false;
    };

    const startScroll = (startFrame, selector, endFrame, offset = 12) => {
      const el = stage.querySelector(selector);
      if (!el) return;
      const from = window.scrollY;
      const to = Math.max(0, el.getBoundingClientRect().top + window.scrollY - offset);
      window.__tgScrollAnim = { from, to, start: startFrame, end: endFrame };
    };

    // Frame 6 — Coding: filter category and open the Full-Stack 5-Panel Dev Studio detail.
    if (frame === 6) {
      clickInStage('[data-tg-action="category"][data-category="Coding"]');
      clickInStage('[data-tg-action="select"][data-blueprint-id="fullstack_dev_studio"]');
      startScroll(6, '[data-tg-detail]', 11);
    }

    // Frame 16 — Gaming: filter category and open the 120Hz Sim-Racing 6DoF Telemetry Rig detail.
    if (frame === 16) {
      window.__tgScrollAnim = null;
      window.scrollTo(0, 0);
      clickInStage('[data-tg-action="category"][data-category="Gaming"]');
      clickInStage('[data-tg-action="select"][data-blueprint-id="sim_racing_rig"]');
      startScroll(16, '[data-tg-detail]', 21);
    }

    // Frame 26 — Cinema: filter category, open IMAX 200" Private Cinema detail + protocol JSON preview.
    if (frame === 26) {
      window.__tgScrollAnim = null;
      window.scrollTo(0, 0);
      clickInStage('[data-tg-action="category"][data-category="Cinema"]');
      clickInStage('[data-tg-action="select"][data-blueprint-id="imax_private_cinema"]');
      clickInStage('[data-tg-detail] [data-tg-action="protocol"][data-blueprint-id="imax_private_cinema"]');
    }

    // Frame 34 — Travel: close protocol modal, filter category, open 9-Language Travel Interpreter detail.
    if (frame === 34) {
      clickInStage('[data-tg-action="close-protocol"]');
      clickInStage('[data-tg-action="category"][data-category="Travel"]');
      clickInStage('[data-tg-action="select"][data-blueprint-id="travel_interpreter"]');
      startScroll(34, '[data-tg-detail]', 38);
    }

    // Smooth eased scroll toward the active detail card.
    const anim = window.__tgScrollAnim;
    if (anim && frame >= anim.start && frame <= anim.end) {
      const p = Math.min(1, Math.max(0, (frame - anim.start) / Math.max(1, anim.end - anim.start)));
      const eased = p < 0.5 ? 4 * p * p * p : 1 - Math.pow(-2 * p + 2, 3) / 2;
      window.scrollTo(0, anim.from + (anim.to - anim.from) * eased);
    }
  }`,
};
