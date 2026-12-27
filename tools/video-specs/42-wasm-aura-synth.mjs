// 42 — Live WASM #11: Aura Synth Modular Rack (120Hz)
// Captures real browser WebAssembly execution of ./xr/aura-synth.wasm (Blood 0.0.22)
// through the live bxr.abi v1 runner: five curved modular rack bays, twelve live
// rotary knobs, six catenary patch cables and a 16-bar harmonic oscilloscope ribbon
// orbiting smoothly while pointer clicks on the bays step patches and fire pulses.

export default {
  id: '42-wasm-aura-synth',
  title: 'Live WASM #11: Aura Synth Modular Rack',
  category: 'Blood XR Worlds',
  summary: 'Real Blood 0.0.22 aura-synth.wasm 120Hz 3D modular patch-cable synthesizer & 16-bar oscilloscope running live in WebAssembly with +0 page growth.',
  path: '/__studio.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 15,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-synth', autoStart: true },
  },
  setupScript: `
    const controller = window.__studioController;
    await controller?.loadWorld?.('aura-synth');
    await new Promise((resolve) => setTimeout(resolve, 300));

    // Fit the live runner cleanly inside the 1280x720 capture viewport with an
    // exact 16:10 stage so the WASM pointer ray and the Stage 2D projection agree.
    const styleId = 'clip-fit-42-wasm-aura-synth';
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
    // enters pointer mode and each bay click steps the synth patch + fires a pulse.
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

    // Smooth 6DoF orbit: gentle yaw sweep across the curved five-bay rack with a
    // rocking pitch so the knobs, patch cables and oscilloscope tilt in depth.
    const targetYaw = 0.20 * Math.sin(t * Math.PI * 2.0);
    const targetPitch = 0.04 + 0.11 * Math.sin(t * Math.PI * 2.0 + 0.55);

    const press = (key) => {
      canvas.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
    };
    let guard = 0;
    while (yaw < targetYaw - 0.045 && guard < 80) { press('ArrowRight'); yaw += 0.08; guard += 1; }
    while (yaw > targetYaw + 0.045 && guard < 80) { press('ArrowLeft'); yaw -= 0.08; guard += 1; }
    while (pitch < targetPitch - 0.025 && guard < 200) { press('ArrowDown'); pitch += 0.06; guard += 1; }
    while (pitch > targetPitch + 0.025 && guard < 200) { press('ArrowUp'); pitch -= 0.06; guard += 1; }

    // Rhythmic bay clicks: down on click frames, release on the next frame, and
    // hover back across the rack in between so every press is a fresh trigger.
    const clickFrames = [3, 9, 15, 21, 27, 33, 39];
    const baySequence = [0, 2, 4, 1, 3, 0, 2];
    let clickIndex = -1;
    let mode = 'hover';
    for (let i = 0; i < clickFrames.length; i += 1) {
      if (frame === clickFrames[i]) { clickIndex = i; mode = 'down'; break; }
      if (frame === clickFrames[i] + 1) { clickIndex = i; mode = 'up'; break; }
    }
    if (clickIndex < 0) {
      let next = 0;
      for (let i = 0; i < clickFrames.length; i += 1) {
        if (clickFrames[i] > frame) { next = i; break; }
        next = (i + 1) % clickFrames.length;
      }
      clickIndex = next;
      mode = 'hover';
    }
    const bay = baySequence[clickIndex];

    // Rack geometry in corridor space (matches aura-synth.wasm): bay centres sit
    // along a curved arc at local (bayX, RACK_Y, curveDepth) from the eye.
    const bayX = (bay - 2) * 0.215;
    const u = bayX / 0.5375;
    const depth = 1.12 - 0.10 * u * u;
    const colX = Math.cos(yaw) * bayX - Math.sin(yaw) * depth;
    const rowY = -0.03;
    const colZ = -Math.sin(yaw) * bayX - Math.cos(yaw) * depth;

    // Same yaw*pitch camera quaternion and 70deg / 16:10 projector as the runner.
    const cy = Math.cos(yaw * 0.5);
    const sy = Math.sin(yaw * 0.5);
    const cp = Math.cos(pitch * 0.5);
    const sp = Math.sin(pitch * 0.5);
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
    const dx = colX;
    const dy = rowY;
    const dz = colZ;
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
      pointerId: 42,
      pointerType: 'mouse',
      isPrimary: true,
      button: 0,
      clientX,
      clientY,
    };

    if (mode === 'down') {
      canvas.dispatchEvent(new PointerEvent('pointermove', { ...basePointer, buttons: 0 }));
      canvas.dispatchEvent(new PointerEvent('pointerdown', { ...basePointer, buttons: 1 }));
    } else if (mode === 'up') {
      canvas.dispatchEvent(new PointerEvent('pointerup', { ...basePointer, buttons: 0 }));
    } else {
      canvas.dispatchEvent(new PointerEvent('pointermove', { ...basePointer, buttons: 0 }));
    }

    if (typeof controller.render === 'function') controller.render();
  }`,
};
