// 13 — Live Blood XR WASM: Aura Pulse (120Hz)
// Captures real browser WebAssembly execution of ./xr/aura-pulse.wasm
// (Blood 0.0.22) through the live bxr.abi v1 runner, orbiting the neon
// rhythm orb arcade and tapping left/right catch zones to fire live bursts.

export default {
  id: '13-wasm-aura-pulse',
  title: 'Live Blood XR WASM: Aura Pulse (120Hz)',
  category: 'Blood XR Worlds',
  summary: '120Hz bare-hand rhythm orb arcade compiled from Blood 0.0.22 to 63.2 KB gzipped WASM.',
  path: '/__studio.html?title=Aura+Pulse+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 30,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-pulse' },
  },
  setupScript: `
    if (window.__studioController && typeof window.__studioController.loadWorld === 'function') {
      await window.__studioController.loadWorld('aura-pulse');
    }
    await new Promise((r) => setTimeout(r, 300));

    // Fit the full live runner (header, world tabs, 16:10 WASM stage, HUD and
    // controls) inside the 1280x720 capture viewport without cropping.
    const fit = document.createElement('style');
    fit.id = 'studio-fit-13-wasm-aura-pulse';
    fit.textContent = \`
      #studio-stage { width: 920px !important; margin: 8px auto !important; }
      .lwr-root { padding: 10px !important; gap: 8px !important; border-radius: 14px !important; }
      .lwr-title { font-size: 16px !important; }
      .lwr-worlds { padding: 0 0 2px !important; }
      .lwr-world-btn { padding: 5px 9px !important; font-size: 11px !important; }
      .lwr-hint { font-size: 9px !important; padding: 3px 6px !important; }
      .lwr-btn { padding: 5px 10px !important; }
      .lwr-dimming { padding: 3px 8px !important; }
      .lwr-dimming input { width: 90px !important; }
    \`;
    document.head.appendChild(fit);

    window.scrollTo(0, 0);
    const canvas = document.querySelector('[data-lwr-canvas]') || document.querySelector('canvas');
    if (canvas && typeof canvas.scrollIntoView === 'function') {
      canvas.scrollIntoView({ block: 'center', inline: 'center' });
      window.scrollTo(0, 0);
    }
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
  `,
  stepScript: `(t, frame, total) => {
    const canvas = document.querySelector('[data-lwr-canvas]') || document.querySelector('canvas');
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    if (!rect.width || !rect.height) return;
    const state = window.__auraPulseDemo || (window.__auraPulseDemo = {
      dragPrev: null,
      dragUntil: 11,
      taps: [
        { down: 13, up: 15, u: 0.36, v: 0.48 },
        { down: 18, up: 20, u: 0.64, v: 0.46 },
        { down: 23, up: 25, u: 0.35, v: 0.56 },
        { down: 28, up: 30, u: 0.65, v: 0.54 },
        { down: 33, up: 35, u: 0.44, v: 0.40 },
        { down: 38, up: 40, u: 0.58, v: 0.60 },
      ],
    });
    const px = (u) => rect.left + rect.width * u;
    const py = (v) => rect.top + rect.height * v;
    const fire = (type, x, y, buttons) => {
      canvas.dispatchEvent(new PointerEvent(type, {
        bubbles: true,
        cancelable: true,
        composed: true,
        pointerId: 1,
        pointerType: 'mouse',
        isPrimary: true,
        button: type === 'pointermove' && !buttons ? -1 : 0,
        buttons,
        clientX: x,
        clientY: y,
      }));
    };

    // Phase 1 (frames 0-11): smooth 6DoF pointer-drag orbit around the arcade.
    if (frame <= state.dragUntil) {
      const k = Math.min(1, frame / state.dragUntil);
      const angle = Math.PI * 0.9 * k;
      const targetX = px(0.50 + Math.cos(angle) * 0.16 - 0.16 * (1 - k));
      const targetY = py(0.57 - Math.sin(angle) * 0.14);
      if (frame === 0 || !state.dragPrev) {
        state.dragPrev = { x: px(0.50), y: py(0.57) };
        fire('pointermove', state.dragPrev.x, state.dragPrev.y, 0);
        fire('pointerdown', state.dragPrev.x, state.dragPrev.y, 1);
      }
      const prev = state.dragPrev;
      const nextX = prev.x + (targetX - prev.x) * 0.7;
      const nextY = prev.y + (targetY - prev.y) * 0.7;
      state.dragPrev = { x: nextX, y: nextY };
      fire('pointermove', nextX, nextY, 1);
      if (frame === state.dragUntil) {
        fire('pointerup', nextX, nextY, 0);
        state.dragPrev = null;
      }
      return;
    }

    // Phase 2: precise rhythmic taps on the left (cyan) and right (crimson)
    // catch zones so the WASM orb radar snaps, charges and bursts neon rings.
    for (const tap of state.taps) {
      const x = px(tap.u);
      const y = py(tap.v);
      if (frame === tap.down) {
        fire('pointermove', x, y, 0);
        fire('pointerdown', x, y, 1);
      } else if (frame === tap.up) {
        fire('pointermove', x, y, 1);
        fire('pointerup', x, y, 0);
      }
    }
  }`,
};
