// 17 — Live Blood XR WASM: Aura Beat Grid (120Hz)
// Captures real browser WebAssembly execution of ./xr/aura-beats.wasm (Blood 0.0.22)
// through the live bxr.abi v1 runner: a curved 8x4 holographic step sequencer
// with bouncing spectrum pillars, orbited with the 6DoF camera controls while
// pointer clicks poke pads across the grid.

export default {
  id: '17-wasm-aura-beats',
  title: 'Live Blood XR WASM: Aura Beat Grid (120Hz)',
  category: 'Blood XR Worlds',
  summary: 'Curved 8x4 holographic step sequencer with bouncing spectrum pillars and bare-hand pad poking.',
  path: '/__studio.html?title=Aura+Beat+Grid+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-beats' },
  },
  setupScript: `
    const controller = window.__studioController;
    await controller?.loadWorld?.('aura-beats');
    await new Promise((resolve) => setTimeout(resolve, 300));

    // Fit the live runner cleanly inside the 1280x720 capture viewport with an
    // exact 16:10 stage so the WASM pointer ray and the Stage 2D projection agree.
    const styleId = 'clip-fit-17-wasm-aura-beats';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1040px !important; margin: 8px auto !important; padding: 0 !important; }
        .lwr-root {
          width: 1040px !important;
          height: auto !important;
          padding: 6px 12px 8px !important;
          gap: 5px !important;
          border-radius: 16px !important;
        }
        .lwr-header { min-height: 20px !important; }
        .lwr-title { font-size: 15px !important; }
        .lwr-badge { padding: 3px 7px !important; font-size: 10px !important; }
        .lwr-status { font-size: 11px !important; }
        .lwr-worlds { padding: 0 0 2px !important; gap: 4px !important; }
        .lwr-world-btn { padding: 3px 6px !important; font-size: 10px !important; border-radius: 7px !important; gap: 4px !important; }
        .lwr-world-dot { width: 5px !important; height: 5px !important; }
        .lwr-world-hz { font-size: 8px !important; }
        .lwr-stage {
          flex: 0 0 auto !important;
          width: 960px !important;
          height: 600px !important;
          min-height: 0 !important;
          aspect-ratio: auto !important;
          align-self: center !important;
          border: 0 !important;
          border-radius: 12px !important;
        }
        .lwr-canvas { width: 100% !important; height: 100% !important; }
        .lwr-hint { display: none !important; }
        .lwr-controls { padding: 1px 2px 0 !important; }
        .lwr-btn { padding: 5px 9px !important; font-size: 11px !important; border-radius: 8px !important; }
        .lwr-dimming { padding: 4px 8px !important; font-size: 10px !important; }
        .lwr-dimming input { width: 84px !important; }
        .lwr-stat { padding: 4px 7px !important; font-size: 10px !important; }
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

    // Treat the synthetic pointer as a desktop mouse so the real WASM world
    // enters pointer mode and each grid click toggles the pad under the cursor.
    if (controller?.session) controller.session.device = 1;
    if (typeof controller?.setDimming === 'function') controller.setDimming(5);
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
    if (!telemetry) return;
    let yaw = telemetry.yaw;
    let pitch = telemetry.pitch;

    // Smooth 6DoF orbit: rock pitch through ±14° so the curved grid and
    // spectrum pillars tilt in depth, with a gentle yaw sweep for parallax.
    const targetYaw = 0.09 * Math.sin(t * Math.PI * 2.0);
    const targetPitch = 0.24 * Math.sin(t * Math.PI * 2.0);

    const press = (key) => {
      canvas.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
    };
    let guard = 0;
    while (yaw < targetYaw - 0.045 && guard < 80) { press('ArrowRight'); yaw += 0.08; guard += 1; }
    while (yaw > targetYaw + 0.045 && guard < 80) { press('ArrowLeft'); yaw -= 0.08; guard += 1; }
    while (pitch < targetPitch - 0.025 && guard < 200) { press('ArrowDown'); pitch += 0.06; guard += 1; }
    while (pitch > targetPitch + 0.025 && guard < 200) { press('ArrowUp'); pitch -= 0.06; guard += 1; }

    // Pads initially OFF that we poke ON, spread across all four tracks and eight steps.
    const padSequence = [
      [0, 1], [1, 0], [3, 2], [2, 0], [0, 3],
      [1, 4], [2, 2], [3, 6], [0, 5], [2, 6],
    ];

    // Cycle: two hover frames, one press frame, one release frame. The idle gap
    // also lets the runner's 120ms click latch expire so every press is a fresh tap.
    let padIndex = 0;
    let mode = 'hover';
    if (frame >= 2) {
      const phase = (frame - 2) % 4;
      const cycle = Math.floor((frame - 2) / 4);
      if (phase === 0) { padIndex = cycle; mode = 'down'; }
      else if (phase === 1) { padIndex = cycle; mode = 'up'; }
      else { padIndex = cycle + 1; mode = 'hover'; }
    }
    padIndex = Math.max(0, Math.min(padSequence.length - 1, padIndex));
    const [track, step] = padSequence[padIndex];

    // Project the chosen pad through the exact corridor + head quaternion math
    // used by the WASM world and the runner's 70° / 16:10 projector.
    const colX = (step - 3.5) * 0.175;
    const depth = 1.02 - 0.16 * Math.pow(colX / 0.6125, 2);
    const rowY = -0.05 + (1.5 - track) * 0.14;
    const cy = Math.cos(yaw * 0.5);
    const sy = Math.sin(yaw * 0.5);
    const cp = Math.cos(pitch * 0.5);
    const sp = Math.sin(pitch * 0.5);
    const dx = cy * colX - sy * depth;
    const dy = rowY;
    const dz = -sy * colX - cy * depth;
    const qx = cy * sp;
    const qy = sy * cp;
    const qz = -sy * sp;
    const qw = cy * cp;
    const r00 = 1 - 2 * (qy * qy + qz * qz);
    const r01 = 2 * (qx * qy - qz * qw);
    const r02 = 2 * (qx * qz + qy * qw);
    const r10 = 2 * (qx * qy + qz * qw);
    const r11 = 1 - 2 * (qx * qx + qz * qz);
    const r12 = 2 * (qy * qz - qx * qw);
    const r20 = 2 * (qx * qz - qy * qw);
    const r21 = 2 * (qy * qz + qx * qw);
    const r22 = 1 - 2 * (qx * qx + qy * qy);
    const vx = r00 * dx + r10 * dy + r20 * dz;
    const vy = r01 * dx + r11 * dy + r21 * dz;
    const vz = r02 * dx + r12 * dy + r22 * dz;
    const viewDepth = Math.max(0.05, -vz);
    const tanHalf = Math.tan(35 * Math.PI / 180);
    const px = Math.max(0.02, Math.min(0.98, 0.5 + vx / (2 * viewDepth * tanHalf * 1.6)));
    const py = Math.max(0.02, Math.min(0.98, 0.5 - vy / (2 * viewDepth * tanHalf)));

    const rect = canvas.getBoundingClientRect();
    const clientX = rect.left + px * rect.width;
    const clientY = rect.top + py * rect.height;
    const basePointer = {
      bubbles: true,
      cancelable: true,
      composed: true,
      pointerId: 17,
      pointerType: 'mouse',
      isPrimary: true,
      button: 0,
      clientX,
      clientY,
    };

    if (mode === 'down') {
      canvas.dispatchEvent(new PointerEvent('pointerdown', { ...basePointer, buttons: 1 }));
    } else if (mode === 'up') {
      canvas.dispatchEvent(new PointerEvent('pointerup', { ...basePointer, buttons: 0 }));
    } else {
      canvas.dispatchEvent(new PointerEvent('pointermove', { ...basePointer, buttons: 0 }));
    }

    if (typeof controller.render === 'function') controller.render();
  }`,
};
