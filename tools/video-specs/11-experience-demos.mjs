// Video capture spec 11 — Cinema, Gaming & Productivity Scenarios.
// Mounts the interactive experience-demos lab and steps through movie night,
// gaming, and productivity beats via in-stage scenario buttons.

export default {
  id: '11-experience-demos',
  title: 'Cinema, Gaming & Productivity Scenarios',
  category: 'Spatial OS',
  summary: 'Interactive side-by-side scenarios showing Blood Aura adapting across movie nights, gaming, and work.',
  path: '/__studio.html?title=Experience+Demos',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 8,
  mountLab: {
    modulePath: './js/experience-demos.js',
    exportName: 'mountExperienceDemos',
    options: {},
  },
  setupScript: `
    const cinema = document.querySelector('#studio-stage .exp-lab--cinema');
    if (cinema) {
      window.scrollTo(0, cinema.getBoundingClientRect().top + window.scrollY - 14);
    }
    window.__expScrollAnchor = (sel) => {
      const el = document.querySelector(sel);
      return el ? el.getBoundingClientRect().top + window.scrollY - 14 : 0;
    };
  `,
  stepScript: `async (t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;
    const clickInStage = (selector) => {
      const el = stage.querySelector(selector);
      if (el && typeof el.click === 'function') el.click();
    };

    const cinemaY = window.__expScrollAnchor ? window.__expScrollAnchor('.exp-lab--cinema') : 0;
    const gamingY = window.__expScrollAnchor ? window.__expScrollAnchor('.exp-lab--gaming') : 0;

    // Frame 6 — Movie Night: switch to 3D SBS immersive cinema + Cinema Bass EQ.
    if (frame === 6) {
      clickInStage('[data-cinema-aspect="3d_sbs"]');
      clickInStage('[data-cinema-eq="cinema_bass"]');
    }

    // Frames 10–17 — smooth scroll transition from cinema lab down to gaming lab.
    if (frame >= 10 && frame <= 17) {
      const p = Math.min(1, Math.max(0, (frame - 10) / 7));
      const eased = p < 0.5 ? 4 * p * p * p : 1 - Math.pow(-2 * p + 2, 3) / 2;
      window.scrollTo(0, cinemaY + (gamingY - cinemaY) * eased);
    }

    // Frame 18 — Gaming: PS5 120Hz DP-In source + chevron cyan HUD.
    if (frame === 18) {
      clickInStage('[data-gaming-source="ps5"]');
      clickInStage('[data-hud-style="chevron"]');
      clickInStage('[data-hud-color="cyan"]');
    }

    // Frame 30 — Productivity: MacBook Pro 120Hz desktop + emerald cross reticle.
    if (frame === 30) {
      clickInStage('[data-gaming-source="macbook"]');
      clickInStage('[data-hud-style="cross"]');
      clickInStage('[data-hud-color="emerald"]');
    }
  }`,
};
