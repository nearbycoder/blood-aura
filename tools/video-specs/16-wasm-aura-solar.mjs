// 16-wasm-aura-solar — Live Blood XR WASM: Aura Solar Orrery (120Hz)
// Captures the real WebAssembly solar-system world (./xr/aura-solar.wasm)
// running inside the live bxr.abi v1 runner, with a smooth 6DoF camera move
// around the glowing sun, orbiting planets, Saturn rings and Earth's Moon.

export default {
  id: '16-wasm-aura-solar',
  title: 'Live Blood XR WASM: Aura Solar Orrery (120Hz)',
  category: 'Blood XR Worlds',
  summary: 'Keplerian 8-planet solar system with Saturn rings and Earth Moon in 58.7 KB gzipped WASM.',
  path: '/__studio.html?title=Aura+Solar+Orrery+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-solar' },
  },
  setupScript: `
    const controller = window.__studioController;
    await controller?.loadWorld?.('aura-solar');
    await new Promise((resolve) => setTimeout(resolve, 300));

    // Fit the full runner UI (canvas + HUD + controls) inside the 1280x720 frame.
    const stage = document.getElementById('studio-stage');
    if (stage) {
      stage.style.width = '900px';
      stage.style.margin = '8px auto';
    }
    controller?.setDimming?.(5);

    // Pre-pose the live camera before frame 0: pulled back so the whole
    // orrery fits, and slightly elevated above the ecliptic plane.
    const canvas = document.querySelector('[data-lwr-canvas]');
    if (canvas) {
      const press = (key) => canvas.dispatchEvent(new KeyboardEvent('keydown', {
        key,
        bubbles: true,
        cancelable: true,
      }));
      for (let i = 0; i < 5; i += 1) press('-');
      for (let i = 0; i < 7; i += 1) press('ArrowUp');
    }
  `,
  stepScript: `async (t) => {
    const controller = window.__studioController;
    const canvas = document.querySelector('[data-lwr-canvas]');
    if (!controller || !canvas) return;

    const telemetry = typeof controller.getTelemetry === 'function' ? controller.getTelemetry() : null;
    if (!telemetry) return;

    const key = (name) => canvas.dispatchEvent(new KeyboardEvent('keydown', {
      key: name,
      bubbles: true,
      cancelable: true,
    }));

    // Hold the pulled-back framing (zoom ~0.59) so all eight orbits stay visible.
    let zoom = Number(telemetry.zoom) || 1;
    const targetZoom = 0.59;
    if (zoom > targetZoom + 0.02) key('-');
    else if (zoom < targetZoom - 0.02) key('+');

    // Smooth eased 6DoF orbit sway around the sun and planets, with a gentle
    // elevation undulation so Saturn's rings and the Earth-Moon pair read clearly.
    const targetYaw = 0.34 * Math.sin(Math.PI * 2 * t - 0.65);
    const targetPitch = -0.42 + 0.06 * Math.sin(Math.PI * 2 * t + 0.4);

    let yaw = Number(telemetry.yaw) || 0;
    let pitch = Number(telemetry.pitch) || 0;

    const YAW_STEP = 0.08;
    const PITCH_STEP = 0.06;

    // Keyboard orbit controls on the runner canvas (ArrowLeft/Right = yaw,
    // ArrowUp/Down = pitch), matching the real interactive 6DoF handler.
    if (targetYaw > yaw) {
      const presses = Math.min(2, Math.round((targetYaw - yaw) / YAW_STEP));
      for (let i = 0; i < presses; i += 1) key('ArrowRight');
    } else if (targetYaw < yaw) {
      const presses = Math.min(2, Math.round((yaw - targetYaw) / YAW_STEP));
      for (let i = 0; i < presses; i += 1) key('ArrowLeft');
    }

    if (targetPitch > pitch) {
      const presses = Math.min(2, Math.round((targetPitch - pitch) / PITCH_STEP));
      for (let i = 0; i < presses; i += 1) key('ArrowDown');
    } else if (targetPitch < pitch) {
      const presses = Math.min(2, Math.round((pitch - targetPitch) / PITCH_STEP));
      for (let i = 0; i < presses; i += 1) key('ArrowUp');
    }
  }`,
};
