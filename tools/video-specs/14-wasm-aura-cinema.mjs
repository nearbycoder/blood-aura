// Blood Aura — Video Capture Spec 14: Live Blood XR WASM Aura Cinema (90Hz)
// Captures real WebAssembly execution of site/xr/aura-cinema.wasm through
// js/live-wasm-runner.js with a smooth per-frame camera orbit drag.

export default {
  id: '14-wasm-aura-cinema',
  title: 'Live Blood XR WASM: Aura Cinema (90Hz)',
  category: 'Blood XR Worlds',
  summary: 'Curved theater auditorium and ambient lighting compiled from Blood 0.0.22 to 97.9 KB gzip.',
  path: '/__studio.html?title=Aura+Cinema+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-cinema' },
  },
  setupScript: `
    await window.__studioController?.loadWorld?.('aura-cinema');
    await new Promise((resolve) => setTimeout(resolve, 300));
    const canvas = window.__studioController?.canvas;
    if (canvas) {
      const rect = canvas.getBoundingClientRect();
      window.__orbit = {
        x0: rect.left + rect.width * 0.45,
        y0: rect.top + rect.height * 0.45,
      };
      canvas.dispatchEvent(new PointerEvent('pointerdown', {
        clientX: window.__orbit.x0,
        clientY: window.__orbit.y0,
        button: 0,
        pointerId: 1,
        bubbles: true,
      }));
      window.scrollTo(0, 0);
    }
  `,
  stepScript: `(t, frame, total) => {
    const canvas = window.__studioController?.canvas;
    const orbit = window.__orbit;
    if (!canvas || !orbit) return;
    // Smooth 6DoF orbit: horizontal drag yaws the camera, gentle vertical arc
    // adds a subtle pitch sweep across the 42 captured frames.
    const x = orbit.x0 + 46 * t;
    const y = orbit.y0 - 12 * Math.sin(Math.PI * t);
    canvas.dispatchEvent(new PointerEvent('pointermove', {
      clientX: x,
      clientY: y,
      button: 0,
      pointerId: 1,
      bubbles: true,
    }));
    if (frame === total - 1) {
      canvas.dispatchEvent(new PointerEvent('pointerup', {
        clientX: x,
        clientY: y,
        button: 0,
        pointerId: 1,
        bubbles: true,
      }));
    }
  }`,
  posterFrameIndex: 18,
};
