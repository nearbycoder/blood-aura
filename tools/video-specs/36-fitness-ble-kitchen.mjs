// 36 — BLE FTMS Cycling HUD & Spatial Kitchen Companion
// Captures the live Everyday-Wear fitness lab: peripheral-safe BLE FTMS
// cycling HUD stepping through Endurance Z2 → Sweet Spot → VO2max Sprints
// intervals, then switching to the Spatial Kitchen tab to scale servings
// 2 → 6, advance recipe steps and run parallel cooking timers.

export default {
  id: '36-fitness-ble-kitchen',
  title: 'BLE FTMS Cycling HUD & Spatial Kitchen Companion',
  category: 'Travel & Smart Home',
  summary: 'Peripheral-safe heart-rate/wattage workout HUD plus hands-free recipe scaling and parallel timers.',
  path: '/__studio.html?title=Fitness+and+Kitchen+HUD',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 700,
  posterFrameIndex: 17,
  mountLab: {
    modulePath: './js/fitness-lifestyle-demo.js',
    exportName: 'mountFitnessLifestyleDemo',
    options: {},
  },
  setupScript: `
    // Fit the full two-tab lab inside the 1280x720 capture viewport.
    const styleId = 'clip-fit-36-fitness-ble-kitchen';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1280px !important; margin: 0 !important; padding: 0 !important; }
        .fld-lab {
          height: 720px !important;
          padding: 8px 14px 10px !important;
          gap: 7px !important;
          border-radius: 0 !important;
          border: 0 !important;
          overflow: hidden !important;
        }
        .fld-top { flex-wrap: nowrap !important; align-items: center !important; gap: 10px !important; }
        .fld-top-copy { max-width: none !important; flex: 1 1 auto !important; min-width: 0 !important; }
        .fld-eyebrow { display: none !important; }
        .fld-title { margin: 0 !important; font-size: 18px !important; line-height: 1.2 !important; white-space: nowrap !important; }
        .fld-subtitle { display: none !important; }
        .fld-spec-pill { flex-wrap: nowrap !important; flex: 0 0 auto !important; padding: 3px !important; border-radius: 9px !important; gap: 3px !important; }
        .fld-spec-pill span { padding: 2px 6px !important; font-size: 8.5px !important; border-radius: 6px !important; }
        .fld-tabs { padding: 3px !important; gap: 5px !important; border-radius: 11px !important; flex-wrap: nowrap !important; }
        .fld-tab { flex: 1 1 0 !important; padding: 6px 10px !important; font-size: 11px !important; border-radius: 8px !important; }
        .fld-panel { gap: 7px !important; }

        /* Fitness tab */
        .fld-presets { gap: 6px !important; }
        .fld-preset { padding: 6px 9px !important; gap: 1px !important; border-radius: 10px !important; }
        .fld-preset-name { font-size: 11.5px !important; }
        .fld-preset-meta { font-size: 9px !important; }
        .fld-hud { aspect-ratio: auto !important; min-height: 0 !important; height: 400px !important; border-radius: 13px !important; flex: none !important; }
        .fld-hud-corner { padding: 4px 7px !important; gap: 1px !important; border-radius: 9px !important; }
        .fld-hud-tag { font-size: 7.5px !important; letter-spacing: 0.1em !important; }
        .fld-hud-big span { font-size: 23px !important; }
        .fld-hud-big small { font-size: 9px !important; }
        .fld-hud-zone { font-size: 9px !important; }
        .fld-zone-dot { width: 6px !important; height: 6px !important; }
        .fld-hud-sub { font-size: 8px !important; }
        .fld-hud-metrics { gap: 1px 12px !important; }
        .fld-hud-metrics b { font-size: 9.5px !important; }
        .fld-hud-metrics span { font-size: 7px !important; }
        .fld-hud-coach { font-size: 9px !important; line-height: 1.25 !important; max-width: 250px !important; }
        .fld-hud-clear span { font-size: 8px !important; }
        .fld-workout-controls { padding: 6px 9px !important; gap: 10px !important; border-radius: 11px !important; }
        .fld-play-btn { min-width: 92px !important; padding: 8px 14px !important; font-size: 11.5px !important; border-radius: 9px !important; }
        .fld-control { gap: 2px !important; }
        .fld-slider-label { font-size: 9px !important; }
        .fld-range { height: 16px !important; }
        .fld-zone-strips { gap: 5px !important; }
        .fld-zone-strip { padding: 3px 8px !important; gap: 4px !important; border-radius: 9px !important; }
        .fld-zone-strip-label { font-size: 8px !important; }
        .fld-zone-pill { font-size: 8px !important; padding: 2px 6px !important; }
        .fld-coach-card { padding: 7px 10px !important; border-radius: 11px !important; }
        .fld-coach-tag { margin-bottom: 4px !important; font-size: 8px !important; }
        .fld-coach-history { gap: 2px !important; font-size: 10px !important; }
        .fld-coach-history li::before { top: 5px !important; }

        /* Kitchen tab */
        #fld-panel-kitchen { flex: 1 1 auto !important; gap: 9px !important; }
        #fld-panel-kitchen .fld-recipes { gap: 8px !important; }
        #fld-panel-kitchen .fld-recipe-btn { padding: 9px 12px !important; gap: 2px !important; }
        #fld-panel-kitchen .fld-recipe-btn-title { font-size: 12.5px !important; }
        #fld-panel-kitchen .fld-recipe-btn-meta { font-size: 10px !important; }
        #fld-panel-kitchen .fld-recipe-head { padding: 9px 12px !important; flex-wrap: nowrap !important; }
        #fld-panel-kitchen .fld-recipe-title { font-size: 16px !important; }
        #fld-panel-kitchen .fld-recipe-meta { font-size: 10.5px !important; }
        #fld-panel-kitchen .fld-kitchen-grid { flex: 1 1 0 !important; min-height: 0 !important; overflow: hidden !important; gap: 10px !important; }
        #fld-panel-kitchen .fld-card { padding: 11px 13px !important; border-radius: 12px !important; overflow: hidden !important; }
        #fld-panel-kitchen .fld-card-head { margin-bottom: 7px !important; font-size: 9.5px !important; }
        #fld-panel-kitchen .fld-card-head h5 { font-size: 10.5px !important; }
        #fld-panel-kitchen .fld-ingredients { gap: 3px !important; }
        #fld-panel-kitchen .fld-ingredient { font-size: 11.5px !important; padding-bottom: 4px !important; }
        #fld-panel-kitchen .fld-ingredient-qty { flex-basis: 86px !important; }
        #fld-panel-kitchen .fld-ingredient-name small { display: inline !important; margin-left: 6px !important; font-size: 9px !important; }
        #fld-panel-kitchen .fld-step-instruction { font-size: 12.5px !important; margin-bottom: 5px !important; }
        #fld-panel-kitchen .fld-step-spoken { font-size: 10px !important; margin-bottom: 8px !important; }
        #fld-panel-kitchen .fld-voice-pill { padding: 6px 10px !important; font-size: 10.5px !important; }
        #fld-panel-kitchen .fld-timers-section { padding: 10px 13px !important; border-radius: 12px !important; }
        #fld-panel-kitchen .fld-timers { gap: 8px !important; }
        #fld-panel-kitchen .fld-timer-badge { padding: 7px 9px !important; gap: 5px !important; }
        #fld-panel-kitchen .fld-timer-clock { font-size: 14px !important; }
        #fld-panel-kitchen .fld-kitchen-announce { padding: 7px 10px !important; font-size: 11px !important; }
      \`;
      document.head.appendChild(style);
    }

    const c = window.__studioController;
    if (c) {
      c.setTab('fitness');
      c.togglePlay(true);
      // Warm the BLE FTMS simulation so the HUD starts with live values.
      for (let i = 0; i < 24; i += 1) c.tick(1.5);
    }
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `(t, frame, total) => {
    const c = window.__studioController;
    if (!c) return;
    const click = (sel) => {
      const el = document.querySelector(sel);
      if (el && typeof el.click === 'function') el.click();
    };

    if (frame < 20) {
      // First half: live BLE FTMS cycling HUD stepping through intervals.
      if (frame === 0) {
        c.setTab('fitness');
        c.togglePlay(true);
      }
      if (frame === 7) {
        c.setWorkoutPreset('SWEET_SPOT');
        for (let i = 0; i < 26; i += 1) c.tick(2);
      } else if (frame === 13) {
        c.setWorkoutPreset('VO2MAX_SPRINTS');
        for (let i = 0; i < 28; i += 1) c.tick(2);
      } else {
        for (let i = 0; i < 2; i += 1) c.tick(0.6);
      }
      return;
    }

    // Second half: Spatial Kitchen tab — scale servings and advance steps.
    for (let i = 0; i < 2; i += 1) c.tick(0.6);

    if (frame === 20) {
      c.setTab('kitchen');
    } else if (frame >= 21 && frame <= 24) {
      click('[data-fld-action="servings-inc"]');
    } else if (frame === 25) {
      click('[data-fld-action="next-step"]');
    } else if (frame === 26) {
      click('[data-fld-action="start-step-timer"]');
    } else if (frame === 27) {
      click('[data-fld-action="next-step"]');
    } else if (frame === 28) {
      click('[data-fld-action="start-step-timer"]');
    } else if (frame === 29) {
      click('[data-fld-action="next-step"]');
    }
  }`,
};
