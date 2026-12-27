// Video capture spec 47 — 3D Spatial Mind-Map & Wikilink Notes Vault.
// Mounts the interactive Spatial Mind-Map + Markdown vault lab, selects nodes
// and toggles checklists, switches Radial -> Force layout, then steps through
// the Product Launch Sprint and Trip to Tokyo presets.

export default {
  id: '47-lab-mindmap-notes',
  title: '3D Spatial Mind-Map & Wikilink Notes',
  category: 'Productivity',
  summary: 'Force-directed spatial mind-map graph paired with clickable Markdown checklists, wikilinks, and Mermaid export.',
  path: '/__studio.html?title=Spatial+Mind-Map+Notes',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 700,
  posterFrameIndex: 16,
  mountLab: {
    modulePath: './js/mindmap-notes-lab.js',
    exportName: 'mountMindMapNotesLab',
    options: {},
  },
  setupScript: `
    const styleId = 'clip-fit-47-lab-mindmap-notes';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage {
          width: 1240px !important;
          margin: 12px auto 0 !important;
          padding: 0 !important;
        }
        .mmn {
          padding: 14px 16px !important;
          gap: 10px !important;
          border-radius: 18px !important;
        }
        .mmn *, .mmn *::before, .mmn *::after { transition: none !important; }
        .mmn-header { gap: 8px !important; align-items: center !important; }
        .mmn-title { font-size: 18px !important; }
        .mmn-sub { margin-top: 2px !important; font-size: 11px !important; }
        .mmn-toolbar { gap: 8px !important; }
        .mmn-select-wrap { font-size: 9px !important; gap: 2px !important; }
        .mmn-select { min-width: 190px !important; padding: 5px 8px !important; font-size: 11.5px !important; }
        .mmn-toggle-btn { padding: 6px 11px !important; font-size: 11.5px !important; }
        .mmn-body { gap: 12px !important; grid-template-columns: minmax(0, 1.6fr) minmax(280px, 1fr) !important; }
        .mmn-stage-panel { padding: 10px !important; border-radius: 14px !important; }
        .mmn-stage-meta { margin-bottom: 6px !important; font-size: 10.5px !important; }
        .mmn-stage { min-height: 0 !important; height: 486px !important; overflow: hidden !important; }
        .mmn-svg { height: 486px !important; }
        .mmn-side { gap: 10px !important; }
        .mmn-card { padding: 10px 12px !important; border-radius: 13px !important; }
        .mmn-card-head { margin-bottom: 4px !important; }
        .mmn-card-title { font-size: 14px !important; }
        .mmn-note-meta { margin-bottom: 6px !important; font-size: 10px !important; }
        .mmn-note-body { gap: 3px !important; font-size: 11.5px !important; line-height: 1.38 !important; }
        .mmn-md-heading { font-size: 13px !important; }
        .mmn-checklist { gap: 2px !important; }
        .mmn-check-row { gap: 6px !important; }
        .mmn-note-body ul { margin: 1px 0 !important; padding-left: 16px !important; }
        .mmn-add-form { margin-top: 8px !important; padding-top: 8px !important; gap: 4px !important; }
        .mmn-add-label { font-size: 10px !important; }
        .mmn-input { padding: 5px 8px !important; font-size: 11px !important; }
        .mmn-btn { padding: 5px 9px !important; font-size: 10.5px !important; }
        .mmn-mermaid { max-height: 132px !important; padding: 8px !important; font-size: 10px !important; line-height: 1.35 !important; }
      \`;
      document.head.appendChild(style);
    }
    window.scrollTo(0, 0);
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `(t, frame) => {
    const c = window.__studioController;
    const host = document.getElementById('studio-stage');
    if (!c || !host) return;

    const toggleUnchecked = () => {
      const boxes = host.querySelectorAll('[data-mmn-check-line]');
      for (const box of boxes) {
        if (!box.checked) {
          box.checked = true;
          box.dispatchEvent(new Event('change', { bubbles: true }));
          return;
        }
      }
      if (boxes.length) {
        boxes[0].checked = !boxes[0].checked;
        boxes[0].dispatchEvent(new Event('change', { bubbles: true }));
      }
    };

    const clickNode = (id) => {
      const el = host.querySelector('[data-mmn-node="' + id + '"]');
      if (el) el.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    };

    const setPreset = (id) => {
      const select = host.querySelector('[data-mmn-preset]');
      if (!select) return;
      select.value = id;
      select.dispatchEvent(new Event('change', { bubbles: true }));
    };

    // Aura OS architecture — explore nodes, checklists, and wikilinks.
    if (frame === 4) clickNode('voice');
    if (frame === 8) toggleUnchecked();
    if (frame === 9) {
      const link = host.querySelector('[data-mmn-wikilink="Streaming PCM Audio"]');
      if (link) link.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    }
    if (frame === 11) toggleUnchecked();

    // Frame 13 — flip Radial layout to Force-directed simulation.
    if (frame === 13) {
      const forceBtn = host.querySelector('[data-mmn-layout="force"]');
      if (forceBtn) forceBtn.click();
    }
    if (frame === 16) clickNode('optics');

    // Frame 20 — Product Launch Sprint preset and inspect key workstreams.
    if (frame === 20) {
      setPreset('product-launch-sprint');
      c.selectNode('launch');
    }
    if (frame === 23) clickNode('metrics');
    if (frame === 26) toggleUnchecked();
    if (frame === 28) {
      const link = host.querySelector('[data-mmn-wikilink="Activation Funnel"]');
      if (link) link.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    }
    if (frame === 30) toggleUnchecked();

    // Frame 32 — Trip to Tokyo preset in radial layout.
    if (frame === 32) {
      const radialBtn = host.querySelector('[data-mmn-layout="radial"]');
      if (radialBtn) radialBtn.click();
      setPreset('trip-to-tokyo');
      c.selectNode('tokyo');
    }
    if (frame === 36) clickNode('neighborhoods');
    if (frame === 39) {
      const link = host.querySelector('[data-mmn-wikilink="Shibuya"]');
      if (link) link.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    }
    if (frame === 40) toggleUnchecked();
  }`,
};
