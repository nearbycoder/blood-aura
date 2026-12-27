// Video capture spec 21 — Blood XR 9-World Arcade Launcher.
// Mounts the interactive js/bloodxr-arcade.js gallery and steps through the
// world cards (Aura Solar, Aura Beats, Aura Cyber Deck, Aura Zen), driving the
// live additive-optics 3D preview stage as each world is selected.

export default {
  id: '21-arcade-9world-gallery',
  title: '9-World Blood XR Arcade Launcher',
  category: 'Blood XR Worlds',
  summary: 'Browse, filter, and launch all 9 compiled Blood 0.0.22 WASM XR worlds with instant 3D preview.',
  path: '/__studio.html?title=Blood+XR+9-World+Arcade',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 800,
  posterFrameIndex: 28,
  mountLab: {
    modulePath: './js/bloodxr-arcade.js',
    exportName: 'mountBloodXrArcade',
    options: {},
  },
  setupScript: `
    const controller = window.__studioController;

    // Fit the full 9-world gallery + live 3D preview stage inside 1280x720.
    const styleId = 'clip-fit-21-arcade-9world-gallery';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1280px !important; margin: 0 !important; padding: 0 !important; }
        .bxr-arcade {
          height: 720px !important;
          margin: 0 !important;
          padding: 10px 16px 12px !important;
          border-radius: 0 !important;
          border: 0 !important;
          display: flex !important;
          flex-direction: column !important;
          gap: 8px !important;
          overflow: hidden !important;
        }
        .bxr-head { flex: 0 0 auto !important; align-items: center !important; gap: 10px !important; }
        .bxr-head-copy {
          max-width: none !important;
          display: flex !important;
          align-items: baseline !important;
          gap: 10px !important;
          flex-wrap: nowrap !important;
          min-width: 0 !important;
        }
        .bxr-kicker { font-size: 9px !important; white-space: nowrap !important; }
        .bxr-title { margin: 0 !important; font-size: 21px !important; white-space: nowrap !important; }
        .bxr-sub { display: none !important; }
        .bxr-head-meta { gap: 6px !important; }
        .bxr-chip { padding: 4px 9px !important; font-size: 8.5px !important; }
        .bxr-toolbar { flex: 0 0 auto !important; margin: 0 !important; gap: 8px !important; }
        .bxr-cats { gap: 6px !important; }
        .bxr-pill { min-height: 28px !important; padding: 4px 10px !important; font-size: 11px !important; gap: 5px !important; }
        .bxr-pill-count { font-size: 9px !important; }
        .bxr-search { flex: 0 1 250px !important; max-width: 250px !important; min-width: 190px !important; }
        .bxr-search-input {
          min-height: 29px !important;
          padding: 4px 12px 4px 32px !important;
          font-size: 11px !important;
          background-position: 11px center !important;
        }
        .bxr-layout {
          flex: 1 1 auto !important;
          min-height: 0 !important;
          height: auto !important;
          grid-template-columns: 330px minmax(0, 1fr) !important;
          gap: 12px !important;
          align-items: stretch !important;
        }
        .bxr-gallery {
          height: 100% !important;
          min-height: 0 !important;
          padding: 10px !important;
          border-radius: 18px !important;
          display: flex !important;
          flex-direction: column !important;
          overflow: hidden !important;
        }
        .bxr-gallery-head { margin-bottom: 7px !important; flex: 0 0 auto !important; }
        .bxr-gallery-grid {
          flex: 1 1 auto !important;
          min-height: 0 !important;
          max-height: none !important;
          gap: 5px !important;
          overflow-y: auto !important;
        }
        .bxr-world-card {
          padding: 4px 8px 4px 10px !important;
          gap: 1px !important;
          border-radius: 10px !important;
        }
        .bxr-card-top { min-height: 18px !important; }
        .bxr-card-glyph { width: 18px !important; height: 18px !important; border-radius: 5px !important; font-size: 7px !important; }
        .bxr-card-hz { font-size: 8px !important; }
        .bxr-card-title { font-size: 12px !important; }
        .bxr-card-cat { font-size: 8px !important; }
        .bxr-card-gesture, .bxr-card-preview { display: none !important; }
        .bxr-stage {
          height: 100% !important;
          min-height: 0 !important;
          gap: 6px !important;
          grid-template-rows: auto auto auto auto !important;
          align-content: start !important;
        }
        .bxr-stage-head { gap: 8px !important; min-height: 30px !important; }
        .bxr-stage-title { font-size: 19px !important; }
        .bxr-stage-meta { margin-top: 2px !important; font-size: 9px !important; }
        .bxr-pause { min-height: 26px !important; padding: 3px 10px !important; font-size: 10px !important; }
        .bxr-canvas-wrap { width: 100% !important; aspect-ratio: 16 / 9 !important; }
        .bxr-canvas {
          width: 100% !important;
          height: 100% !important;
          max-height: none !important;
          aspect-ratio: 16 / 9 !important;
        }
        .bxr-hud { padding: 10px 12px !important; }
        .bxr-gesture { display: none !important; }
        .bxr-telemetry { gap: 5px !important; flex-wrap: nowrap !important; overflow: hidden !important; }
        .bxr-badge { padding: 3px 7px !important; font-size: 8.5px !important; border-radius: 7px !important; gap: 4px !important; }
        .bxr-wasm {
          display: flex !important;
          align-items: center !important;
          gap: 8px !important;
          padding: 5px 8px !important;
          border-radius: 12px !important;
          min-height: 0 !important;
        }
        .bxr-wasm-row, .bxr-launch-status, .bxr-wasm-note { display: none !important; }
        .bxr-actions { gap: 6px !important; flex-wrap: nowrap !important; }
        .bxr-btn {
          min-height: 28px !important;
          padding: 4px 11px !important;
          font-size: 10.5px !important;
          gap: 5px !important;
          white-space: nowrap !important;
        }
      \`;
      document.head.appendChild(style);
    }

    try { await document.fonts?.ready; } catch { /* ignore */ }
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    if (typeof controller?.resize === 'function') controller.resize();
    if (controller?.paused && typeof controller.start === 'function') controller.start();
    if (typeof controller?.render === 'function') controller.render();
  `,
  stepScript: `(t, frame, total) => {
    const controller = window.__studioController;
    const root = document.querySelector('[data-bxr-root]');
    if (!root) return;

    // Switch world cards across the clip so the 3D preview stage re-renders
    // each world's bespoke additive-optics preset.
    const worldAtFrame = {
      5: 'aura-solar',
      15: 'aura-beats',
      25: 'aura-cyberdeck',
      34: 'aura-zen',
    };
    const targetWorld = worldAtFrame[frame];
    if (targetWorld) {
      const card = root.querySelector('[data-bxr-world-id="' + targetWorld + '"]');
      if (card && typeof card.click === 'function') card.click();
      else if (controller && typeof controller.selectWorld === 'function') controller.selectWorld(targetWorld);
      if (controller?.paused && typeof controller.start === 'function') controller.start();
      if (typeof controller?.resize === 'function') controller.resize();
    }

    const canvas = root.querySelector('[data-bxr-canvas]');
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    if (!(rect.width > 0 && rect.height > 0)) return;

    // Smooth pointer sweep over the stage so the camera orbits and the HUD
    // readout ticks while each world preview plays.
    const px = 0.5 + 0.24 * Math.sin(t * Math.PI * 2.0);
    const py = 0.52 + 0.14 * Math.cos(t * Math.PI * 2.0);
    const cx = rect.left + rect.width * px;
    const cy = rect.top + rect.height * py;

    if (typeof PointerEvent !== 'undefined') {
      canvas.dispatchEvent(new PointerEvent('pointermove', {
        bubbles: true,
        cancelable: true,
        composed: true,
        pointerId: 21,
        pointerType: 'mouse',
        isPrimary: true,
        clientX: cx,
        clientY: cy,
      }));
    }

    // Pulse an interactive target shortly after each world switch.
    if (frame === 9 || frame === 19 || frame === 29 || frame === 38) {
      if (typeof MouseEvent !== 'undefined') {
        canvas.dispatchEvent(new MouseEvent('click', {
          bubbles: true,
          cancelable: true,
          composed: true,
          clientX: cx,
          clientY: cy,
        }));
      } else if (typeof canvas.click === 'function') {
        canvas.click();
      }
    }
  }`,
};
