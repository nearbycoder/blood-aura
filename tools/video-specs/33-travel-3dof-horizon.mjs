// Video capture spec 33 — Travel 3DoF Horizon Stabilizer & Lux Auto-Dimmer.
// Mounts the live travel-mode lab, switches Airplane Cabin -> High-Speed Train,
// fires banked turns in both profiles, and sweeps the real ambient-lux slider
// from a dark bedroom through office light up to direct sunlight.

export default {
  id: '33-travel-3dof-horizon',
  title: 'Travel 3DoF Horizon Stabilizer & Lux Auto-Dimmer',
  category: 'Travel & Smart Home',
  summary: 'Airplane turbulence & banked-turn stabilization paired with perceptual ambient-lux auto-dimming.',
  path: '/__studio.html?title=Travel+Horizon+Stabilizer',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 800,
  posterFrameIndex: 35,
  mountLab: {
    modulePath: './js/travel-mode-demo.js',
    exportName: 'mountTravelModeDemo',
    options: {},
  },
  setupScript: `
    const controller = window.__studioController;
    if (!controller) throw new Error('Travel mode controller missing');

    // Fit the full travel lab inside the 1280x720 capture viewport.
    const styleId = 'clip-fit-33-travel-3dof-horizon';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1280px !important; margin: 0 !important; padding: 0 !important; }
        .tmd-demo {
          max-width: none !important;
          width: 1280px !important;
          height: 720px !important;
          padding: 12px 18px 10px !important;
          border-radius: 0 !important;
          border: 0 !important;
        }
        .tmd-head { margin-bottom: 8px !important; gap: 6px 16px !important; align-items: center !important; }
        .tmd-head-copy { min-width: 0 !important; flex: 1 1 auto !important; }
        .tmd-kicker { font-size: 9px !important; }
        .tmd-title { margin: 3px 0 0 !important; font-size: 21px !important; }
        .tmd-sub { display: none !important; }
        .tmd-badges { gap: 6px !important; }
        .tmd-badge { padding: 4px 9px !important; font-size: 9px !important; }
        .tmd-vehicle-bar { margin-bottom: 7px !important; gap: 6px 12px !important; }
        .tmd-pills { gap: 6px !important; }
        .tmd-pill { padding: 4px 9px 4px 6px !important; border-radius: 10px !important; gap: 7px !important; }
        .tmd-pill-icon { width: 22px !important; height: 22px !important; font-size: 12px !important; border-radius: 7px !important; }
        .tmd-pill-copy b { font-size: 11px !important; }
        .tmd-pill-copy i { font-size: 8px !important; }
        .tmd-vehicle-blurb { display: none !important; }
        .tmd-toolbar { margin-bottom: 7px !important; padding: 5px 10px !important; gap: 10px !important; border-radius: 11px !important; }
        .tmd-slider-row { gap: 2px !important; min-width: 150px !important; }
        .tmd-slider-turb { flex: 0 1 340px !important; }
        .tmd-slider-label { font-size: 9px !important; }
        .tmd-range { height: 18px !important; }
        .tmd-btn { padding: 6px 11px !important; font-size: 11px !important; border-radius: 9px !important; }
        .tmd-state-chip { padding: 4px 9px !important; font-size: 9px !important; }
        .tmd-stage { border-radius: 14px !important; flex: 0 0 auto !important; }
        .tmd-canvas { height: 234px !important; }
        .tmd-pane-label { top: 8px !important; padding: 4px 8px !important; }
        .tmd-pane-label span { font-size: 8.5px !important; }
        .tmd-pane-label i { font-size: 8px !important; }
        .tmd-strip { margin-top: 7px !important; gap: 6px !important; }
        .tmd-stat { padding: 4px 9px !important; border-radius: 9px !important; }
        .tmd-stat span { font-size: 8px !important; }
        .tmd-stat b { font-size: 14px !important; }
        .tmd-stat i { font-size: 8px !important; }
        .tmd-grid { margin-top: 7px !important; gap: 8px !important; }
        .tmd-panel { padding: 9px 11px !important; border-radius: 12px !important; }
        .tmd-panel-head { margin-bottom: 6px !important; }
        .tmd-panel-title { font-size: 12px !important; }
        .tmd-panel-tag { padding: 3px 7px !important; font-size: 9px !important; }
        .tmd-slider-lux { margin-bottom: 6px !important; }
        .tmd-range-scale { font-size: 8px !important; }
        .tmd-presets { gap: 6px !important; margin-bottom: 7px !important; }
        .tmd-preset { padding: 5px 8px !important; border-radius: 9px !important; }
        .tmd-preset span { font-size: 9px !important; }
        .tmd-preset b { font-size: 11px !important; }
        .tmd-policy-row { margin-bottom: 7px !important; gap: 5px !important; }
        .tmd-policy { padding: 4px 8px !important; font-size: 9px !important; }
        .tmd-lux-readouts { gap: 6px !important; }
        .tmd-lux-card { padding: 6px 8px !important; gap: 2px !important; border-radius: 10px !important; }
        .tmd-lux-card > span { font-size: 8px !important; }
        .tmd-lux-card small { font-size: 8.5px !important; }
        .tmd-lux-figure b { font-size: 19px !important; }
        .tmd-flight-route { padding: 6px 9px !important; margin-bottom: 6px !important; border-radius: 10px !important; }
        .tmd-flight-origin b, .tmd-flight-dest b { font-size: 16px !important; }
        .tmd-flight-grid { gap: 5px !important; margin-bottom: 6px !important; }
        .tmd-flight-grid > div { padding: 5px 8px !important; border-radius: 8px !important; }
        .tmd-flight-grid b { font-size: 12px !important; }
        .tmd-flight-meter { margin-bottom: 7px !important; }
        .tmd-btn-seat { padding: 5px 9px !important; font-size: 10px !important; }
        .tmd-hint { display: none !important; }
      \`;
      document.head.appendChild(style);
    }

    controller.setVehicle('AIRPLANE_CABIN');
    controller.setTurbulence(0.62);
    controller.setLux(1);
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    if (typeof controller.resize === 'function') controller.resize();
    controller.step(16);
  `,
  stepScript: `(t, frame, total) => {
    const controller = window.__studioController;
    if (!controller) return;

    // Beat 1 (frames 0–13): Airplane Cabin turbulence + right banked turn.
    if (frame === 0) {
      controller.setVehicle('AIRPLANE_CABIN');
      controller.setTurbulence(0.62);
      controller.setLux(1);
    }
    if (frame === 4) {
      controller.triggerTurn(1);
    }

    // Beat 2 (frame 14+): switch to High-Speed Train, trigger left banked turn.
    if (frame === 14) {
      controller.setVehicle('HIGH_SPEED_TRAIN');
      controller.setTurbulence(0.68);
    }
    if (frame === 17) {
      controller.triggerTurn(-1);
    }

    // Beat 3 (frames 19–33): sweep the real ambient-lux slider from dark
    // bedroom (~1 lx) through office (~400 lx) up to direct sunlight (~85k lx),
    // then hold sunlight for the final poster frames.
    if (frame >= 19) {
      const p = Math.min(1, Math.max(0, (frame - 19) / 14));
      const eased = p < 0.5 ? 2 * p * p : 1 - Math.pow(-2 * p + 2, 2) / 2;
      const slider = 16.7 + eased * (98.5 - 16.7);
      const luxInput = document.querySelector('#studio-stage [data-tmd-input="lux"]');
      if (luxInput) {
        luxInput.value = slider.toFixed(1);
        luxInput.dispatchEvent(new Event('input', { bubbles: true }));
      } else {
        const lux = 10 ** (-1 + (slider / 100) * 6);
        controller.setLux(lux);
      }
    }

    if (typeof controller.render === 'function') controller.render();
  }`,
};
