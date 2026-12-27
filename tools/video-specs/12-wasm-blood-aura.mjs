// 12 — Live Blood XR WASM: Blood Aura Stage (120Hz)
// Captures real browser WebAssembly execution of ./xr/blood-aura.wasm (Blood 0.0.22)
// through the live bxr.abi v1 runner, orbiting the 3D stage with pointer drag.

export default {
  id: '12-wasm-blood-aura',
  title: 'Live Blood XR WASM: Blood Aura Stage (120Hz)',
  category: 'Blood XR Worlds',
  summary: 'Real compiled blood-aura.wasm running bxr.abi v1 in browser WebAssembly with +0 page growth.',
  path: '/__studio.html?title=Blood+Aura+Stage+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'blood-aura' },
  },
  setupScript: `
    if (window.__studioController && typeof window.__studioController.loadWorld === 'function') {
      await window.__studioController.loadWorld('blood-aura');
    }
    await new Promise((r) => setTimeout(r, 300));
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
  `,
  stepScript: `(t, frame, total) => {
    const canvas = document.querySelector('[data-lwr-canvas]') || document.querySelector('canvas');
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    const cx = rect.left + rect.width / 2;
    const cy = rect.top + rect.height / 2;
    const opts = { bubbles: true, cancelable: true, composed: true, pointerId: 1, pointerType: 'mouse', isPrimary: true, button: 0, buttons: 1 };
    if (frame === 0) {
      window.__wasmOrbitPrev = { x: cx, y: cy };
      canvas.dispatchEvent(new PointerEvent('pointerdown', { ...opts, clientX: cx, clientY: cy }));
    }
    // Smooth pendulum orbit: yaw swings back and forth with gentle pitch sway, keeping the stage framed.
    const prev = window.__wasmOrbitPrev || { x: cx, y: cy };
    const ease = Math.sin(t * Math.PI) * 0.5 + 0.5;
    const dx = Math.cos(t * Math.PI * 2 * 1.25) * 22 * ease;
    const nextX = prev.x + dx;
    const nextY = cy + Math.sin(t * Math.PI * 2 * 1.25) * 10;
    window.__wasmOrbitPrev = { x: nextX, y: nextY };
    canvas.dispatchEvent(new PointerEvent('pointermove', { ...opts, clientX: nextX, clientY: nextY }));
    if (frame === total - 1) {
      canvas.dispatchEvent(new PointerEvent('pointerup', { ...opts, buttons: 0, clientX: nextX, clientY: nextY }));
    }
  }`,
};
