// Video capture spec 34 — Home Assistant & Matter 6DoF Smart Home Hub.
// Mounts the wall-pinned smart home calibration lab and steps through
// Cinema Night → Morning Focus → Hyper Gaming scenes, then toggles
// wall-pinned Matter device tiles.

export default {
  id: '34-smarthome-6dof-wall',
  title: 'Home Assistant & Matter 6DoF Smart Home Hub',
  category: 'Travel & Smart Home',
  summary: 'Wall-pinned lighting, blinds, thermostat, and confirmation-gated smart locks in 6DoF space.',
  path: '/__studio.html?title=Smart+Home+6DoF+Hub',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 28,
  mountLab: {
    modulePath: './js/smarthome-calibration-demo.js',
    exportName: 'mountSmartHomeCalibrationDemo',
    options: {},
  },
  setupScript: `
    const style = document.createElement('style');
    style.textContent = \`
      #studio-stage { margin: 10px auto !important; }
      #studio-stage .shc-lab { padding: 14px 16px !important; gap: 10px !important; }
      #studio-stage .shc-panel { gap: 10px !important; }
      #studio-stage .shc-room { aspect-ratio: 16 / 7.4 !important; min-height: 0 !important; }
    \`;
    document.head.appendChild(style);
    const lab = document.querySelector('#studio-stage .shc-lab');
    if (lab) {
      const scenes = lab.querySelector('.shc-panel:not([hidden]) .shc-scene-btn, #studio-stage [data-shc-action="apply-scene"]');
      const top = scenes ? scenes.getBoundingClientRect().top + window.scrollY - 10 : 0;
      window.scrollTo(0, Math.max(0, top));
    }
  `,
  stepScript: `async (t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;
    const clickInStage = (selector) => {
      const el = stage.querySelector(selector);
      if (el && typeof el.click === 'function') el.click();
    };
    const clickScene = (sceneId) => clickInStage('[data-shc-action="apply-scene"][data-shc-scene="' + sceneId + '"]');
    const clickOrb = (entityId) => clickInStage('[data-shc-orb="' + entityId + '"]');

    // Frame 5 — Cinema Night: dim 5% lights, closed blinds, media on.
    if (frame === 5) {
      clickScene('CINEMA_NIGHT');
    }

    // Frame 15 — Morning Focus: 85% warm lights, open blinds, media off.
    if (frame === 15) {
      clickScene('MORNING_FOCUS');
    }

    // Frame 25 — Hyper Gaming: crimson Hue 70%, blinds closed, media on.
    if (frame === 25) {
      clickScene('HYPER_GAMING');
    }

    // Frame 34 — Toggle wall-pinned Matter device tiles (lights + media).
    if (frame === 34) {
      clickOrb('light.ceiling_lights');
      clickOrb('light.living_room_hue_strip');
      clickOrb('media_player.sonos_bose_arc');
    }
  }`,
};
