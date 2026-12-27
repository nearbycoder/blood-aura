// 43 — Live Blood XR WASM #12: Aura Studio 3D Voxel Sculptor (120Hz)
// Captures real browser WebAssembly execution of site/xr/aura-studio3d.wasm
// through the live bxr.abi v1 runner: a smooth turntable orbit drag, a real
// palette swatch click, symmetry-mirror toggle, and pointer clicks that sculpt
// paired gold voxels onto the cyber-arch and spire.

export default {
  id: '43-wasm-aura-studio3d',
  title: 'Live WASM #12: Aura Studio 3D Voxel Sculptor',
  category: 'Blood XR Worlds',
  summary: 'Real Blood 0.0.22 aura-studio3d.wasm 120Hz 3D spatial voxel turntable with symmetry mirror & neon swatches running live in WebAssembly.',
  path: '/__studio.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 39,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-studio3d', autoStart: true },
  },
  setupScript: `
    await window.__studioController?.loadWorld?.('aura-studio3d');
    await new Promise((resolve) => setTimeout(resolve, 300));
    const controller = window.__studioController;

    // Fit the live runner cleanly inside the 1280x720 capture viewport.
    const styleId = 'clip-fit-43-wasm-aura-studio3d';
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
    if (typeof controller?.resetCamera === 'function') controller.resetCamera();
    const canvasEl = controller?.canvas || document.querySelector('canvas[data-lwr-canvas]');
    if (canvasEl) {
      // Ease the virtual camera back so the full turntable, palette and
      // symmetry mirror fit inside the stage with less additive halo overlap.
      for (let k = 0; k < 2; k += 1) {
        const rect = canvasEl.getBoundingClientRect();
        canvasEl.dispatchEvent(new WheelEvent('wheel', {
          bubbles: true,
          cancelable: true,
          deltaY: 100,
          clientX: rect.left + rect.width * 0.5,
          clientY: rect.top + rect.height * 0.5,
        }));
      }
    }
    // Drive the world as a desktop pointer session so hover + clicks raycast
    // through the real WASM studio controls.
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
        pointerId: 43,
        pointerType: 'mouse',
        isPrimary: true,
        button: 0,
        buttons,
        clientX: x0 + fx * w,
        clientY: y0 + fy * h,
      }));
    };
    if (typeof PointerEvent === 'undefined') return;

    // Desktop-pointer ray constants matching the WASM 16:10 projection (eye at y=1.0).
    const HALF_H = Math.tan((70 * Math.PI / 180) / 2);
    const HALF_W = 1.6 * HALF_H;
    const PITCH = 0.068;
    const BASE_Y = -0.118;
    const STAGE_Y = -0.02;
    const STAGE_D = 1.12;
    const PED_Y = -0.43;
    const PED_D = 1.02;
    const INIT_ANGLE = 0.42;
    const ORBIT_STEP = 0.2617993877991494;
    const ORBIT_X0 = 0.72;
    const ORBIT_X1 = 0.755;
    const ORBIT_Y = 0.32;
    // Dragging the empty rim rotates the turntable: one WASM step on press,
    // then 4.8 rad per unit of normalized cursor travel (NDC cursor), while the
    // runner's 6DoF camera yaw shifts by 0.0065 rad per dragged pixel. The
    // local voxel grid therefore sees the sum of both rotations.
    const dragDx = ORBIT_X1 - ORBIT_X0;
    const cameraYaw = -0.0065 * dragDx * w;
    const angle = INIT_ANGLE + ORBIT_STEP + 4.8 * dragDx - cameraYaw;

    const paletteY = (1 - (PED_Y / PED_D) / HALF_H) / 2;
    const swatchX = (i) => ((((-0.21 + 0.14 * i) / PED_D) / HALF_W) + 1) / 2;
    const mirrorX = (((0.36 / PED_D) / HALF_W) + 1) / 2;
    const cell = (gx, gy) => {
      const lx = gx * PITCH;
      const ly = BASE_Y + gy * PITCH;
      const c = Math.cos(angle);
      const s = Math.sin(angle);
      const dx = c * lx;
      const dy = STAGE_Y + ly;
      const dz = -STAGE_D - s * lx;
      return {
        fx: (((dx / -dz) / HALF_W) + 1) / 2,
        fy: (1 - ((dy / -dz) / HALF_H)) / 2,
      };
    };

    const gold = swatchX(2);
    const cellA = cell(1, 3);
    const cellB = cell(2, 2);
    const cellC = cell(3, 5);
    const cellD = cell(2, 6);

    if (frame === 0) {
      fire('pointermove', ORBIT_X0, ORBIT_Y, 0);
      fire('pointerdown', ORBIT_X0, ORBIT_Y, 1);
    } else if (frame >= 1 && frame <= 12) {
      // Smooth eased turntable orbit across the empty upper-right void.
      const u = frame / 12;
      const ease = u * u * (3 - 2 * u);
      fire('pointermove', ORBIT_X0 + (ORBIT_X1 - ORBIT_X0) * ease, ORBIT_Y, 1);
    } else if (frame === 13) {
      fire('pointermove', ORBIT_X1, ORBIT_Y, 1);
      fire('pointerup', ORBIT_X1, ORBIT_Y, 0);
    } else if (frame === 16) {
      // Click the Solar Gold neon swatch.
      fire('pointermove', gold, paletteY, 0);
      fire('pointerdown', gold, paletteY, 1);
    } else if (frame === 17) {
      fire('pointerup', gold, paletteY, 0);
    } else if (frame === 20) {
      // Toggle the symmetry mirror on.
      fire('pointermove', mirrorX, paletteY, 0);
      fire('pointerdown', mirrorX, paletteY, 1);
    } else if (frame === 21) {
      fire('pointerup', mirrorX, paletteY, 0);
    } else if (frame === 24) {
      fire('pointermove', cellA.fx, cellA.fy, 0);
      fire('pointerdown', cellA.fx, cellA.fy, 1);
    } else if (frame === 25) {
      fire('pointerup', cellA.fx, cellA.fy, 0);
    } else if (frame === 28) {
      fire('pointermove', cellB.fx, cellB.fy, 0);
      fire('pointerdown', cellB.fx, cellB.fy, 1);
    } else if (frame === 29) {
      fire('pointerup', cellB.fx, cellB.fy, 0);
    } else if (frame === 32) {
      fire('pointermove', cellC.fx, cellC.fy, 0);
      fire('pointerdown', cellC.fx, cellC.fy, 1);
    } else if (frame === 33) {
      fire('pointerup', cellC.fx, cellC.fy, 0);
    } else if (frame === 36) {
      fire('pointermove', cellD.fx, cellD.fy, 0);
      fire('pointerdown', cellD.fx, cellD.fy, 1);
    } else if (frame === 37) {
      fire('pointerup', cellD.fx, cellD.fy, 0);
    } else if (frame === 39) {
      // Settle the pointer aside to showcase the finished mirrored gold sculpt.
      fire('pointermove', 0.72, 0.46, 0);
    }

    if (typeof controller.render === 'function') controller.render();
  }`,
};
