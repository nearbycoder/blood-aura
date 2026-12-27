// Blood Aura — demo clip spec 30: 5-Monitor Virtual Desk & 3D Tiling Window Manager.
// Mounts the interactive multi-monitor demo and steps through desk presets
// (Dual 4K Studio -> Triple Dev Panorama -> Penta Command Bridge) plus tiling
// algorithms (Master Stack -> BSP Split) at frames 5, 15, 25 and 34.

export default {
  id: '30-multimonitor-5screen',
  title: '5-Monitor Virtual Desk & 3D Tiling Window Manager',
  category: 'Productivity',
  summary: 'Spawn up to 5 curved macOS/Linux/Windows virtual displays with gaze-focus bitrate allocation.',
  path: '/__studio.html?title=5-Monitor+Virtual+Desk',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 18,
  mountLab: {
    modulePath: './js/multimonitor-desk-demo.js',
    exportName: 'mountMultiMonitorDeskDemo',
    options: {},
  },
  setupScript: `
    const styleId = 'clip-fit-30-multimonitor-5screen';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        .mm-demo, .mm-demo *, .mm-demo *::before, .mm-demo *::after {
          animation: none !important;
          transition: none !important;
        }
        html, body { height: 100% !important; overflow: hidden !important; }
        body { background: #05070d !important; }
        #studio-stage { width: 1280px !important; margin: 0 !important; padding: 0 !important; }
        .mm-demo {
          box-sizing: border-box !important;
          margin: 0 !important;
          padding: 8px 18px 6px !important;
          border: 0 !important;
          border-radius: 0 !important;
          height: 720px !important;
          display: flex !important;
          flex-direction: column !important;
          overflow: hidden !important;
        }
        .mm-head { gap: 8px 18px !important; align-items: center !important; }
        .mm-head-copy { max-width: 900px !important; }
        .mm-kicker { font-size: 8px !important; }
        .mm-title { margin: 2px 0 2px !important; font-size: 20px !important; }
        .mm-sub { font-size: 10px !important; line-height: 1.35 !important; max-width: 100ch !important; }
        .mm-readouts { gap: 8px !important; flex: 1 1 340px !important; max-width: 440px !important; grid-template-columns: repeat(3, minmax(0, 1fr)) !important; }
        .mm-readout { padding: 5px 8px !important; border-radius: 11px !important; gap: 1px !important; }
        .mm-readout-label { font-size: 7.5px !important; }
        .mm-readout-value { font-size: 10.5px !important; }
        .mm-readout-note { font-size: 8px !important; line-height: 1.25 !important; }
        .mm-toolbar {
          display: grid !important;
          grid-template-columns: repeat(3, minmax(0, 1fr)) !important;
          align-items: start !important;
          margin-top: 7px !important;
          padding-top: 7px !important;
          gap: 6px 14px !important;
        }
        .mm-control-block { gap: 3px !important; }
        .mm-control-label { font-size: 8px !important; }
        .mm-pills { gap: 5px !important; }
        .mm-pill { padding: 3px 8px !important; border-radius: 10px !important; gap: 6px !important; }
        .mm-pill-glyph { width: 17px !important; height: 17px !important; border-radius: 6px !important; font-size: 9px !important; }
        .mm-pill-copy b { font-size: 10px !important; }
        .mm-pill-copy small { font-size: 8px !important; }
        .mm-stage-wrap {
          margin-top: 8px !important;
          gap: 10px !important;
          grid-template-columns: minmax(0, 1fr) 240px !important;
          flex: 1 1 0 !important;
          min-height: 0 !important;
        }
        .mm-stage {
          min-height: 0 !important;
          height: 100% !important;
          padding: 10px 14px !important;
          border-radius: 18px !important;
        }
        .mm-monitors { min-height: 0 !important; height: 100% !important; align-items: center !important; }
        .mm-monitor { gap: 5px !important; }
        .mm-side { gap: 6px !important; }
        .mm-panel { padding: 7px 9px !important; border-radius: 12px !important; gap: 5px !important; }
        .mm-btn { padding: 5px 8px !important; border-radius: 10px !important; gap: 7px !important; }
        .mm-btn-glyph { width: 20px !important; height: 20px !important; font-size: 11px !important; }
        .mm-btn-copy b { font-size: 10px !important; }
        .mm-btn-copy small { font-size: 8px !important; }
        .mm-preview-head { font-size: 8.5px !important; }
        .mm-layout-grid { min-height: 64px !important; }
        .mm-os-note { font-size: 8.5px !important; line-height: 1.25 !important; }
        .mm-footer { margin-top: 5px !important; padding-top: 4px !important; gap: 2px 12px !important; }
        .mm-summary, .mm-seam { font-size: 8px !important; line-height: 1.25 !important; }
        .mm-range-scale { font-size: 7.5px !important; }
      \`;
      document.head.appendChild(style);
    }

    const controller = window.__studioController;
    if (controller?.setPreset) controller.setPreset('PENTA_COMMAND_BRIDGE');
    if (controller?.setAlgorithm) controller.setAlgorithm('MASTER_STACK');
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `(t, frame, total) => {
    const controller = window.__studioController;
    if (!controller) return;

    // Frame 5 — Dual 4K Studio with Master Stack tiling.
    if (frame === 5) {
      if (controller.setPreset) controller.setPreset('DUAL_4K_STUDIO');
      if (controller.setAlgorithm) controller.setAlgorithm('MASTER_STACK');
      if (controller.focusMonitor) controller.focusMonitor(1);
    }

    // Frame 15 — Triple Dev Panorama.
    if (frame === 15) {
      if (controller.setPreset) controller.setPreset('TRIPLE_DEV_PANORAMA');
      if (controller.focusMonitor) controller.focusMonitor(1);
    }

    // Frame 25 — Penta Command Bridge (5 curved displays).
    if (frame === 25) {
      if (controller.setPreset) controller.setPreset('PENTA_COMMAND_BRIDGE');
      if (controller.focusMonitor) controller.focusMonitor(2);
    }

    // Frame 34 — switch tiling from Master Stack to recursive BSP Split.
    if (frame === 34) {
      if (controller.setAlgorithm) controller.setAlgorithm('BSP_SPLIT');
    }
  }`,
};
