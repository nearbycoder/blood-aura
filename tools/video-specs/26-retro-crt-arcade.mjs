// Video capture spec 26 — Retro CRT Arcade & 120Hz OLED BFI
// Mounts the live retro CRT shader lab (pixel starfighter + integer scaling)
// into #studio-stage and cycles CRT presets + toggles 120Hz BFI at frames
// 6, 16, 26 and 34 while steering the ship across the curved glass.

const RETRO_FIT_CSS = [
  'html, body { height: 100% !important; overflow: hidden !important; }',
  '#studio-stage { width: 1240px !important; margin: 8px auto 0 !important; padding: 0 !important; }',

  /* Two-column broadcast layout: curved CRT on the left, telemetry/deck on the right. */
  '.rcrt {',
  '  display: grid !important;',
  '  grid-template-columns: minmax(0, 1fr) 452px !important;',
  '  grid-template-rows: auto auto 1fr auto !important;',
  '  grid-template-areas: "stage head" "stage comparator" "stage controls" "stage footer" !important;',
  '  column-gap: 14px !important;',
  '  row-gap: 9px !important;',
  '  height: 702px !important;',
  '  box-sizing: border-box !important;',
  '  padding: 12px 14px 10px !important;',
  '  border-radius: 22px !important;',
  '  overflow: hidden !important;',
  '}',
  '.rcrt::before { opacity: 0.4 !important; }',
  '.rcrt > .rcrt-head { grid-area: head; }',
  '.rcrt > .rcrt-stage { grid-area: stage; display: flex !important; min-height: 0 !important; }',
  '.rcrt > .rcrt-stage > .rcrt-canvas { width: 100% !important; height: 100% !important; flex: 1 1 auto !important; min-height: 0 !important; }',
  '.rcrt > .rcrt-comparator { grid-area: comparator; }',
  '.rcrt > .rcrt-controls { grid-area: controls; }',
  '.rcrt > .rcrt-footer { grid-area: footer; }',
  '.rcrt > .rcrt-sr { position: absolute !important; }',

  /* Header + live Aura readouts */
  '.rcrt .rcrt-head { flex-direction: column !important; flex-wrap: nowrap !important; align-items: stretch !important; gap: 8px !important; }',
  '.rcrt .rcrt-titles { gap: 4px !important; }',
  '.rcrt .rcrt-eyebrow { font-size: 9.5px !important; letter-spacing: 0.17em !important; }',
  '.rcrt .rcrt-title { font-size: 27px !important; line-height: 1.04 !important; }',
  '.rcrt .rcrt-subtitle { max-width: none !important; font-size: 11.5px !important; line-height: 1.45 !important; }',
  '.rcrt .rcrt-readouts { align-items: stretch !important; gap: 6px !important; }',
  '.rcrt .rcrt-readout, .rcrt .rcrt-bfi-readout {',
  '  align-items: flex-start !important;',
  '  padding: 6px 10px !important;',
  '  border-radius: 10px !important;',
  '  font-size: 9.8px !important;',
  '  line-height: 1.4 !important;',
  '  text-align: left !important;',
  '}',
  '.rcrt .rcrt-readout::before, .rcrt .rcrt-bfi-readout::before { margin-top: 3px !important; width: 6px !important; height: 6px !important; }',

  /* Motion-clarity comparator */
  '.rcrt .rcrt-comparator {',
  '  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) 84px !important;',
  '  gap: 7px 10px !important;',
  '  padding: 8px 10px !important;',
  '  border-radius: 12px !important;',
  '}',
  '.rcrt .rcrt-compare-lane { gap: 5px !important; }',
  '.rcrt .rcrt-compare-label { font-size: 7.6px !important; letter-spacing: 0.04em !important; }',
  '.rcrt .rcrt-compare-track { height: 15px !important; }',
  '.rcrt .rcrt-compare-dot, .rcrt .rcrt-compare-ghost { top: 3px !important; }',
  '.rcrt .rcrt-compare-verdict { min-width: 0 !important; font-size: 8.5px !important; line-height: 1.35 !important; }',

  /* Preset deck + toggles + shader sliders */
  '.rcrt .rcrt-controls { gap: 11px !important; justify-content: center !important; }',
  '.rcrt .rcrt-groups { grid-template-columns: 1.4fr 1fr 1.08fr !important; gap: 7px !important; }',
  '.rcrt .rcrt-group { padding: 9px 8px 10px !important; gap: 6px !important; border-radius: 12px !important; }',
  '.rcrt .rcrt-group-label { font-size: 8.5px !important; letter-spacing: 0.1em !important; }',
  '.rcrt .rcrt-pills { gap: 4px !important; }',
  '.rcrt .rcrt-pill { padding: 4px 5px !important; font-size: 8px !important; letter-spacing: 0.01em !important; }',
  '.rcrt .rcrt-toggle { padding: 6px 12px !important; font-size: 9.5px !important; }',
  '.rcrt .rcrt-toggles { gap: 7px !important; }',
  '.rcrt .rcrt-sliders { display: grid !important; grid-template-columns: repeat(2, minmax(0, 1fr)) !important; gap: 6px !important; }',
  '.rcrt .rcrt-param { min-width: 0 !important; padding: 6px 9px !important; gap: 6px !important; font-size: 9px !important; border-radius: 9px !important; }',
  '.rcrt .rcrt-range { flex: 1 1 50px !important; min-width: 40px !important; }',

  /* Footer hint */
  '.rcrt .rcrt-hint { font-size: 8.5px !important; line-height: 1.4 !important; }',
].join('\n');

export default {
  id: '26-retro-crt-arcade',
  title: 'Retro CRT Arcade & 120Hz OLED BFI',
  category: 'Gaming',
  summary: 'Authentic Trinitron scanlines, phosphor aperture grille, and 120Hz Black Frame Insertion.',
  path: '/__studio.html?title=Retro+CRT+Arcade',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 20,
  mountLab: {
    modulePath: './js/retro-crt-demo.js',
    exportName: 'mountRetroCrtDemo',
    options: {},
  },
  setupScript: `
    const stage = document.getElementById('studio-stage');
    if (!stage) throw new Error('Missing #studio-stage');
    window.scrollTo(0, 0);

    // Frame the full CRT lab inside the 1280x720 capture viewport.
    const styleId = 'clip-fit-26-retro-crt-arcade';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = ${JSON.stringify(RETRO_FIT_CSS)};
      document.head.appendChild(style);
    }

    // Open on BFI enabled so every beat below toggles 120Hz Black Frame Insertion.
    const bfiBtn = stage.querySelector('button[data-action="bfi"]');
    if (bfiBtn && stage.querySelector('.rcrt')?.getAttribute('data-bfi') !== 'true') {
      bfiBtn.click();
    }

    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));

    const controller = window.__studioController;
    if (controller && typeof controller.resize === 'function') {
      controller.resize();
      if (typeof controller.render === 'function') controller.render();
    }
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

    // Frames 6, 16, 26, 34 — cycle through CRT presets and toggle 120Hz BFI.
    const schedule = {
      6: { system: 'NEOGEO', mask: 'SLOT_MASK', bezel: 'NEON_TOKYO', toggleBfi: true, fire: false },
      16: { system: 'PS1', mask: 'PVM_TRIAD', bezel: 'SONY_PVM', toggleBfi: true, fire: true },
      26: { system: 'GENESIS', mask: 'TRINITRON_GRILLE', bezel: 'CYBER_PRISM', toggleBfi: true, fire: false },
      34: { system: 'ARCADE_TATE', mask: 'SLOT_MASK', bezel: 'NEON_TOKYO', toggleBfi: true, fire: true },
    };
    const beat = schedule[frame];
    if (beat) {
      clickInStage('button[data-system="' + beat.system + '"]');
      clickInStage('button[data-mask="' + beat.mask + '"]');
      clickInStage('button[data-bezel="' + beat.bezel + '"]');
      if (beat.toggleBfi) clickInStage('button[data-action="bfi"]');
    }

    // Sweep the pointer across the CRT so the starfighter weaves and the reticle tracks.
    const canvas = stage.querySelector('canvas[data-rcrt-canvas]') || stage.querySelector('canvas');
    if (canvas && typeof canvas.getBoundingClientRect === 'function') {
      const rect = canvas.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0 && typeof PointerEvent !== 'undefined') {
        const nx = 0.5 + 0.34 * Math.sin(t * Math.PI * 2.1 - 0.55);
        const ny = 0.36 + 0.08 * Math.sin(t * Math.PI * 3.2);
        const clientX = rect.left + rect.width * nx;
        const clientY = rect.top + rect.height * ny;
        const base = {
          bubbles: true,
          cancelable: true,
          pointerId: 26,
          pointerType: 'mouse',
          isPrimary: true,
          clientX,
          clientY,
        };
        canvas.dispatchEvent(new PointerEvent('pointermove', { ...base, buttons: 0 }));
        if (beat && beat.fire) {
          canvas.dispatchEvent(new PointerEvent('pointerdown', { ...base, button: 0, buttons: 1 }));
          canvas.dispatchEvent(new PointerEvent('pointerup', { ...base, button: 0, buttons: 0 }));
        }
      }
    }
  }`,
};
