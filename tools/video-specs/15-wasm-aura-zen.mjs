// 15 — Live Blood XR WASM: Aura Zen Garden (90Hz)
// Captures real browser WebAssembly execution of ./xr/aura-zen.wasm (Blood 0.0.22)
// through the live bxr.abi v1 runner: gentle pointer-orbit of the raked sand garden
// followed by clicks on the pond and sand tray that spawn luminous cyan ripples.

export default {
  id: '15-wasm-aura-zen',
  title: 'Live Blood XR WASM: Aura Zen Garden (90Hz)',
  category: 'Blood XR Worlds',
  summary: 'Interactive raked sand garden, bonsai blossoms, swimming koi, and bare-hand water ripples.',
  path: '/__studio.html?title=Aura+Zen+Garden+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 22,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-zen' },
  },
  setupScript: `
    await window.__studioController?.loadWorld?.('aura-zen');
    await new Promise((r) => setTimeout(r, 300));

    // Fit the full live runner (header, world tabs, 16:10 WASM stage, HUD and
    // controls) inside the 1280x720 viewport without cropping.
    const fit = document.createElement('style');
    fit.id = 'studio-fit-15-wasm-aura-zen';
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
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
  `,
  stepScript: `async (t, frame, total) => {
    const canvas = document.querySelector('[data-lwr-canvas]') || document.querySelector('canvas');
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    if (!(rect.width > 0 && rect.height > 0)) return;

    const ctrl = window.__studioController;
    const telemetry = ctrl && typeof ctrl.getTelemetry === 'function' ? ctrl.getTelemetry() : null;
    const yaw = telemetry && Number.isFinite(telemetry.yaw) ? telemetry.yaw : 0;
    const pitch = telemetry && Number.isFinite(telemetry.pitch) ? telemetry.pitch : 0;
    const zoom = telemetry && Number.isFinite(telemetry.zoom) ? telemetry.zoom : 1;
    const centerY = telemetry && Number.isFinite(telemetry.centerY) ? telemetry.centerY : 1.55;

    // Match the runner's 960x540 additive-optics projector so clicks land on real garden geometry.
    const LOGICAL_W = 960;
    const LOGICAL_H = 540;
    const project = (tx, ty, tz) => {
      const cy = Math.cos(yaw / 2), sy = Math.sin(yaw / 2);
      const cp = Math.cos(pitch / 2), sp = Math.sin(pitch / 2);
      const qx = cy * sp, qy = sy * cp, qz = -sy * sp, qw = cy * cp;
      const r00 = 1 - 2 * (qy * qy + qz * qz), r01 = 2 * (qx * qy - qz * qw), r02 = 2 * (qx * qz + qy * qw);
      const r10 = 2 * (qx * qy + qz * qw), r11 = 1 - 2 * (qx * qx + qz * qz), r12 = 2 * (qy * qz - qx * qw);
      const r20 = 2 * (qx * qz - qy * qw), r21 = 2 * (qy * qz + qx * qw), r22 = 1 - 2 * (qx * qx + qy * qy);
      const dx = tx;
      const dy = ty - centerY;
      const dz = tz;
      const viewX = r00 * dx + r10 * dy + r20 * dz;
      const viewY = r01 * dx + r11 * dy + r21 * dz;
      const viewZ = r02 * dx + r12 * dy + r22 * dz;
      const depth = -viewZ;
      const fov = (70 * Math.PI / 180) / Math.min(3, Math.max(0.45, zoom));
      const focal = (LOGICAL_H / 2) / Math.tan(fov / 2);
      const sx = LOGICAL_W / 2 + (viewX * focal) / Math.max(0.05, depth);
      const sy2 = LOGICAL_H / 2 - (viewY * focal) / Math.max(0.05, depth);
      return { fx: sx / LOGICAL_W, fy: sy2 / LOGICAL_H };
    };
    const toClient = (fx, fy) => ({ x: rect.left + fx * rect.width, y: rect.top + fy * rect.height });
    const send = (type, pt, buttons, extra = {}) => {
      canvas.dispatchEvent(new PointerEvent(type, {
        bubbles: true, cancelable: true, composed: true,
        pointerId: 1, pointerType: 'mouse', isPrimary: true,
        button: type === 'pointermove' ? -1 : 0, buttons,
        clientX: pt.x, clientY: pt.y, ...extra,
      }));
    };

    const state = window.__zenCapture || (window.__zenCapture = {});
    const ORBIT_END = 12;
    if (frame === 0 || !state.start) {
      state.start = toClient(0.47, 0.46);
      state.end = toClient(0.53, 0.475);
      state.last = { ...state.start };
      send('pointerdown', state.start, 1);
      return;
    }

    if (frame <= ORBIT_END) {
      const u = Math.min(1, frame / ORBIT_END);
      const eased = u * u * (3 - 2 * u);
      const pt = {
        x: state.start.x + (state.end.x - state.start.x) * eased,
        y: state.start.y + (state.end.y - state.start.y) * eased,
      };
      send('pointermove', pt, 1);
      state.last = pt;
      if (frame === ORBIT_END) {
        send('pointerup', pt, 0);
      }
      return;
    }

    // Two distinct clicks: first on the koi pond, then on the raked sand tray.
    const CLICK_FRAMES = [13, 26];
    const clickIdx = CLICK_FRAMES.indexOf(frame);
    if (clickIdx >= 0) {
      const target = clickIdx === 0
        ? project(0.30, 1.143, -1.00)
        : project(0.02, 1.143, -0.90);
      const pt = toClient(
        Math.min(0.86, Math.max(0.14, target.fx)),
        Math.min(0.88, Math.max(0.34, target.fy)),
      );
      send('pointermove', pt, 0);
      send('pointerdown', pt, 1);
      state.last = pt;
      // Hold across one real animation frame so bxr_frame observes the press edge.
      await new Promise((r) => requestAnimationFrame(r));
      send('pointerup', pt, 0);
      return;
    }

    if (frame > ORBIT_END) {
      send('pointermove', state.last || { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 }, 0);
    }
  }`,
};
