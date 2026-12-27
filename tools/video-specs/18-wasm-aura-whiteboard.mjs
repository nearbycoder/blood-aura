// 18 — Live Blood XR WASM: Aura Whiteboard 3D (120Hz)
// Captures real browser WebAssembly execution of site/xr/aura-whiteboard.wasm
// through the live bxr.abi v1 runner, air-sketching pointer strokes across the
// holographic canvas and orbiting to reveal the volumetric 3D stroke depth.

export default {
  id: '18-wasm-aura-whiteboard',
  title: 'Live Blood XR WASM: Aura Whiteboard 3D (120Hz)',
  category: 'Blood XR Worlds',
  summary: 'Air-drawn 3D glowing strokes, holographic canvas frame, and pinch-sketching in 60.6 KB gzip.',
  path: '/__studio.html?title=Aura+Whiteboard+3D+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-whiteboard' },
  },
  setupScript: `
    await window.__studioController?.loadWorld?.('aura-whiteboard');
    await new Promise((resolve) => setTimeout(resolve, 300));
    const controller = window.__studioController;

    // Fit the live runner cleanly inside the 1280x720 capture viewport.
    const styleId = 'clip-fit-18-wasm-aura-whiteboard';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1280px !important; margin: 0 !important; padding: 0 !important; }
        .lwr-root {
          height: 720px !important;
          min-height: 720px !important;
          padding: 10px 14px 12px !important;
          gap: 8px !important;
          border-radius: 0 !important;
          border: 0 !important;
        }
        .lwr-stage {
          flex: 0 0 auto !important;
          align-self: center !important;
          width: 904px !important;
          height: 565px !important;
          min-height: 0 !important;
          aspect-ratio: 16 / 10 !important;
        }
        .lwr-hint { display: none !important; }
      \`;
      document.head.appendChild(style);
    }

    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    if (controller?.paused && typeof controller.start === 'function') controller.start();
    if (typeof controller?.render === 'function') controller.render();
  `,
  stepScript: `(t, frame, total) => {
    const controller = window.__studioController;
    if (!controller) return;
    const canvas = controller.canvas || document.querySelector('canvas[data-lwr-canvas]');
    if (!canvas) return;

    if (controller.paused && typeof controller.start === 'function') controller.start();

    const rect = canvas.getBoundingClientRect();
    if (!(rect.width > 0 && rect.height > 0)) return;
    const x0 = rect.left;
    const y0 = rect.top;
    const w = rect.width;
    const h = rect.height;

    const fire = (type, fx, fy, buttons) => {
      canvas.dispatchEvent(new PointerEvent(type, {
        bubbles: true,
        cancelable: true,
        composed: true,
        pointerId: 18,
        pointerType: 'mouse',
        isPrimary: true,
        button: 0,
        buttons,
        clientX: x0 + fx * w,
        clientY: y0 + fy * h,
      }));
    };

    if (typeof PointerEvent === 'undefined') return;

    if (frame === 0) {
      // Reset to the default view, then zoom out with real wheel events so the
      // emblem, palette dock, and spatial frame all fit inside the stage.
      if (typeof controller.resetCamera === 'function') controller.resetCamera();
      for (let k = 0; k < 5; k += 1) {
        canvas.dispatchEvent(new WheelEvent('wheel', {
          bubbles: true,
          cancelable: true,
          deltaY: 100,
          clientX: x0 + w * 0.5,
          clientY: y0 + h * 0.5,
        }));
      }
      // Begin an air-drawn gesture near the center of the canvas, then orbit.
      const startX = 0.43;
      const startY = 0.52;
      window.__wb18Prev = { x: startX, y: startY };
      fire('pointerdown', startX, startY, 1);
    }

    const prev = window.__wb18Prev || { x: 0.5, y: 0.5 };
    let nextX;
    let nextY;

    if (t < 0.42) {
      // Sketch a glowing cursive stroke while banking up-right into the canvas.
      const u = t / 0.42;
      nextX = 0.43 + u * 0.0426 + Math.sin(u * Math.PI * 2.0) * 0.008;
      nextY = 0.52 - u * 0.061 + Math.sin(u * Math.PI * 3.0) * 0.005;
    } else if (t < 0.48) {
      // Lift the pointer briefly between the stroke and the orbit.
      if (frame === Math.round((total - 1) * 0.43)) {
        fire('pointerup', prev.x, prev.y, 0);
        window.__wb18Released = true;
      }
      nextX = prev.x;
      nextY = prev.y;
    } else {
      // Re-press and sweep a 6DoF orbit back across the board to reveal depth.
      if (window.__wb18Released && !window.__wb18OrbitDown) {
        window.__wb18OrbitDown = true;
        fire('pointerdown', prev.x, prev.y, 1);
      }
      const u = (t - 0.48) / 0.52;
      const ease = u * u * (3 - 2 * u);
      nextX = 0.4726 - ease * 0.0494;
      nextY = 0.459 + Math.sin(u * Math.PI) * 0.008 - ease * 0.004;
    }

    const stepX = prev.x + (nextX - prev.x) * 0.55;
    const stepY = prev.y + (nextY - prev.y) * 0.55;
    window.__wb18Prev = { x: stepX, y: stepY };
    fire('pointermove', stepX, stepY, 1);

    if (frame === total - 1) {
      fire('pointerup', stepX, stepY, 0);
    }

    if (typeof controller.render === 'function') controller.render();
  }`,
};
