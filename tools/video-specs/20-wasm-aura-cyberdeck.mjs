// Video capture spec 20 — Live Blood XR WASM: Aura Cyber Deck (120Hz)
// Captures real WebAssembly execution of site/xr/aura-cyberdeck.wasm mounted
// through js/live-wasm-runner.js, orbiting the holographic crystal core and
// telemetry pillars with the runner's real 6DoF camera controls.

export default {
  id: '20-wasm-aura-cyberdeck',
  title: 'Live Blood XR WASM: Aura Cyber Deck (120Hz)',
  category: 'Blood XR Worlds',
  summary: 'Spinning network crystal core, 16 live telemetry pillars, and tilting holographic ops slates.',
  path: '/__studio.html?title=Aura+Cyber+Deck+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-cyberdeck' },
  },
  setupScript: `
    const controller = window.__studioController;
    await controller?.loadWorld?.('aura-cyberdeck');
    await new Promise((resolve) => setTimeout(resolve, 300));

    // Fit the live runner cleanly inside the 1280x720 capture viewport.
    const styleId = 'clip-fit-20-wasm-aura-cyberdeck';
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
          flex: 1 1 auto !important;
          height: auto !important;
          min-height: 0 !important;
          aspect-ratio: auto !important;
        }
        .lwr-hint { display: none !important; }
      \`;
      document.head.appendChild(style);
    }

    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    const canvasEl = controller?.canvas || document.querySelector('canvas[data-lwr-canvas]');
    if (canvasEl && typeof controller?.resize === 'function') {
      const rect = canvasEl.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0) {
        controller.resize(Math.round(rect.width), Math.round(rect.height));
      }
    }
    if (controller?.paused && typeof controller.start === 'function') controller.start();
    if (typeof controller?.render === 'function') controller.render();
  `,
  stepScript: `(t, frame, total) => {
    const controller = window.__studioController;
    if (!controller) return;
    const canvas = controller.canvas || document.querySelector('canvas[data-lwr-canvas]');
    if (!canvas) return;

    if (controller.paused && typeof controller.start === 'function') controller.start();

    const telemetry = typeof controller.getTelemetry === 'function' ? controller.getTelemetry() : null;
    let yaw = telemetry ? telemetry.yaw : 0;
    let pitch = telemetry ? telemetry.pitch : 0;

    // Smooth 6DoF orbit sweeping around the crystal core and telemetry pillars.
    const eased = t * t * (3 - 2 * t);
    const targetYaw = -0.85 + eased * 2.55;
    const targetPitch = -0.2 + 0.16 * Math.sin(t * Math.PI * 2.0);

    const press = (key) => {
      canvas.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
    };
    let guard = 0;
    while (yaw < targetYaw - 0.04 && guard < 80) { press('ArrowRight'); yaw += 0.08; guard += 1; }
    while (yaw > targetYaw + 0.04 && guard < 80) { press('ArrowLeft'); yaw -= 0.08; guard += 1; }
    while (pitch < targetPitch - 0.03 && guard < 160) { press('ArrowDown'); pitch += 0.06; guard += 1; }
    while (pitch > targetPitch + 0.03 && guard < 160) { press('ArrowUp'); pitch -= 0.06; guard += 1; }

    // Hover pointer over the stage so the live runner tracks the camera focus.
    const rect = canvas.getBoundingClientRect();
    if (rect.width > 0 && rect.height > 0 && typeof PointerEvent !== 'undefined') {
      canvas.dispatchEvent(new PointerEvent('pointermove', {
        pointerId: 20,
        pointerType: 'mouse',
        clientX: rect.left + rect.width * (0.5 + 0.22 * Math.sin(t * Math.PI * 1.6)),
        clientY: rect.top + rect.height * (0.5 + 0.10 * Math.cos(t * Math.PI * 2.0)),
        bubbles: true,
        cancelable: true,
      }));
    }

    if (typeof controller.render === 'function') controller.render();
  }`,
};
