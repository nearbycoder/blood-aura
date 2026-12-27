// 41-wasm-aura-earth — Live Blood XR WASM: Aura Earth 3D Globe (90 Hz)
// Captures the real WebAssembly Aura Earth world (./xr/aura-earth.wasm, Blood
// 0.0.22) running live inside the bxr.abi v1 runner with a smooth pointer-drag
// orbit and real city-beacon clicks that focus New York, London and São Paulo.

export default {
  id: '41-wasm-aura-earth',
  title: 'Live WASM #10: Aura Earth 3D Globe',
  category: 'Blood XR Worlds',
  summary: 'Real Blood 0.0.22 aura-earth.wasm running live in browser WebAssembly at 90Hz with 6 city beacons, orbital satellites, and +0 page growth.',
  path: '/__studio.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 24,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-earth', autoStart: true },
  },
  setupScript: `
    const controller = window.__studioController;
    if (!controller) return;
    await controller.ready;
    await new Promise((resolve) => setTimeout(resolve, 350));

    // Fit the live runner cleanly inside the 1280x720 capture viewport with an
    // exact 16:10 stage (960x600) so the WASM pointer ray and canvas agree.
    const styleId = 'clip-fit-41-wasm-aura-earth';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1040px !important; margin: 6px auto !important; padding: 0 !important; }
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
        .lwr-canvas {
          width: 100% !important;
          height: 100% !important;
          filter: brightness(0.8) contrast(1.12) saturate(1.35);
        }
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

    // Scroll the world tab strip so the active Aura Earth Globe tab is visible.
    const worldsEl = controller?.elements?.worlds;
    const activeBtn = controller?.elements?.worldButtons?.get?.('aura-earth');
    if (worldsEl && activeBtn) {
      const target = activeBtn.offsetLeft - worldsEl.offsetLeft
        - (worldsEl.clientWidth - activeBtn.offsetWidth) / 2;
      worldsEl.scrollLeft = Math.max(0, target);
    }

    // Treat the synthetic pointer as a desktop mouse so the real WASM globe
    // enters pointer mode (drag to orbit, click a city beacon to focus it).
    if (controller?.session) controller.session.device = 1;

    // One-time state readout buffer for live beacon projection (allocated at
    // setup; the WASM world itself stays at exact +0 page growth per frame).
    try {
      const e = controller?.session?.e;
      if (e && typeof e.blood_alloc === 'function' && !window.__earthStateAt) {
        window.__earthStateAt = e.blood_alloc(80, 16) >>> 0;
      }
    } catch (err) {
      window.__earthStateAt = 0;
    }

    if (typeof controller?.setDimming === 'function') controller.setDimming(5);
    if (controller?.paused && typeof controller.start === 'function') controller.start();
    if (typeof controller?.render === 'function') controller.render();
  `,
  stepScript: `(t, frame, total) => {
    const controller = window.__studioController;
    if (!controller) return;
    const canvas = controller.canvas || document.querySelector('canvas[data-lwr-canvas]');
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    if (!(rect.width > 0 && rect.height > 0)) return;
    if (controller.paused && typeof controller.start === 'function') controller.start();

    const telemetry = typeof controller.getTelemetry === 'function' ? controller.getTelemetry() : null;
    if (!telemetry) return;

    const session = controller.session;
    const D2R = Math.PI / 180;
    const TAN_HALF = Math.tan(35 * D2R);
    const ASPECT = 16 / 10;
    const CENTER = [0, 1.45, -1.5];
    const GLOBE_R = 0.36;
    const TILT_Z = -0.409;
    const CITIES = [
      { idx: 0, lat: 35.6762, lon: 139.6503 },
      { idx: 1, lat: 40.7128, lon: -74.0060 },
      { idx: 2, lat: 51.5074, lon: -0.1278 },
      { idx: 3, lat: 37.7749, lon: -122.4194 },
      { idx: 4, lat: -33.8688, lon: 151.2093 },
      { idx: 5, lat: -23.5505, lon: -46.6333 },
    ];
    const ORDER = [1, 2, 5, 3, 0, 4];

    // Exact quaternion math matching the WASM earth world and runner camera.
    const qmul = (a, b) => [
      a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
      a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
      a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
      a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
    ];
    const qrot = (q, v) => {
      const tx = 2 * (q[1] * v[2] - q[2] * v[1]);
      const ty = 2 * (q[2] * v[0] - q[0] * v[2]);
      const tz = 2 * (q[0] * v[1] - q[1] * v[0]);
      return [
        v[0] + q[3] * tx + (q[1] * tz - q[2] * ty),
        v[1] + q[3] * ty + (q[2] * tx - q[0] * tz),
        v[2] + q[3] * tz + (q[0] * ty - q[1] * tx),
      ];
    };
    const qYaw = (a) => [0, Math.sin(a / 2), 0, Math.cos(a / 2)];
    const qTilt = [0, 0, Math.sin(TILT_Z / 2), Math.cos(TILT_Z / 2)];
    const qPitch = (a) => [Math.sin(a / 2), 0, 0, Math.cos(a / 2)];

    const projectPoint = (p, eye, yaw, pitch) => {
      const cy = Math.cos(yaw / 2);
      const sy = Math.sin(yaw / 2);
      const cp = Math.cos(pitch / 2);
      const sp = Math.sin(pitch / 2);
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
      const dx = p[0] - eye[0];
      const dy = p[1] - eye[1];
      const dz = p[2] - eye[2];
      const vx = r00 * dx + r10 * dy + r20 * dz;
      const vy = r01 * dx + r11 * dy + r21 * dz;
      const vz = r02 * dx + r12 * dy + r22 * dz;
      const depth = -vz;
      if (!(depth > 0.05)) return null;
      const ndcX = vx / (depth * TAN_HALF * ASPECT);
      const ndcY = vy / (depth * TAN_HALF);
      return { x: 0.5 + 0.5 * ndcX, y: 0.5 - 0.5 * ndcY, depth };
    };

    // Live earth_state() words: selected, spin (milli-deg), zoom (milli).
    let st = null;
    try {
      const at = window.__earthStateAt || 0;
      if (session && session.e && typeof session.e.earth_state === 'function' && at > 0) {
        const n = session.e.earth_state(session.h, at, 20) >>> 0;
        if (n >= 20) st = Array.from(new Uint32Array(session.e.memory.buffer, at, 20));
      }
    } catch (err) {
      st = null;
    }

    const eye = [0, Number(telemetry.centerY) || 1.35, 0];
    const yaw = Number(telemetry.yaw) || 0;
    const pitch = Number(telemetry.pitch) || 0;
    let cities = [];
    if (st) {
      const spinRad = ((st[1] % 360000) / 1000) * D2R;
      const zoom = st[2] / 1000;
      // WASM globe pitch returns to 0 once a horizontal drag releases.
      const rot = qmul(qPitch(0), qmul(qTilt, qYaw(spinRad)));
      const r = GLOBE_R * zoom;
      cities = CITIES.map((c) => {
        const lat = c.lat * D2R;
        const lon = c.lon * D2R;
        const local = [Math.cos(lat) * Math.sin(lon), Math.sin(lat), Math.cos(lat) * Math.cos(lon)];
        const rl = qrot(rot, local);
        const world = [CENTER[0] + rl[0] * r, CENTER[1] + rl[1] * r, CENTER[2] + rl[2] * r];
        const proj = projectPoint(world, eye, yaw, pitch);
        const ox = world[0] - CENTER[0];
        const oy = world[1] - CENTER[1];
        const oz = world[2] - CENTER[2];
        const ex = eye[0] - world[0];
        const ey = eye[1] - world[1];
        const ez = eye[2] - world[2];
        const facing = (ox * ex + oy * ey + oz * ez) / (r * (Math.hypot(ex, ey, ez) || 1));
        return { idx: c.idx, proj, facing, zoom };
      });
    }

    const picked = window.__earthPicked || (window.__earthPicked = []);
    const pickTarget = (slotKey) => {
      if (!cities.length) return null;
      const excluded = picked.filter((p) => p.slot !== slotKey).map((p) => p.idx);
      const good = cities.filter((c) => (
        c.proj
        && c.facing > 0.12
        && excluded.indexOf(c.idx) === -1
        && c.proj.x > 0.1 && c.proj.x < 0.9
        && c.proj.y > 0.12 && c.proj.y < 0.88
      ));
      for (const idx of ORDER) {
        const hit = good.find((g) => g.idx === idx);
        if (hit) return hit;
      }
      return good[0] || null;
    };
    const rememberPick = (slotKey, hit) => {
      const existing = picked.find((p) => p.slot === slotKey);
      if (existing) {
        if (hit) {
          existing.idx = hit.idx;
          existing.x = hit.proj.x;
          existing.y = hit.proj.y;
        }
        return existing;
      }
      const entry = hit
        ? { slot: slotKey, idx: hit.idx, x: hit.proj.x, y: hit.proj.y }
        : { slot: slotKey, idx: -1, x: 0.5, y: 0.46 };
      picked.push(entry);
      return entry;
    };

    // Pointer dispatch helpers (real PointerEvents on the runner canvas).
    const fire = (type, x, y, down) => {
      const cx = rect.left + Math.max(0.01, Math.min(0.99, x)) * rect.width;
      const cy = rect.top + Math.max(0.01, Math.min(0.99, y)) * rect.height;
      canvas.dispatchEvent(new PointerEvent(type, {
        bubbles: true,
        cancelable: true,
        composed: true,
        pointerId: 41,
        pointerType: 'mouse',
        isPrimary: true,
        button: 0,
        buttons: down ? 1 : 0,
        clientX: cx,
        clientY: cy,
      }));
    };

    const smooth = (u) => {
      const c = Math.max(0, Math.min(1, u));
      return c * c * (3 - 2 * c);
    };

    // ── Choreography (42 frames @ 12 fps = 3.5 s) ───────────────────────────
    // 0..10   : smooth pointer-drag orbit (left -> right, gentle vertical arc)
    // 12..14  : click & focus city beacon #1
    // 17..19  : click & focus city beacon #2
    // 22..24  : click & focus city beacon #3
    // 27..37  : smooth reverse pointer-drag orbit sweeping back across the globe
    // 38..41  : settle hover
    const drag1 = { x0: 0.29, y0: 0.56, dx: 0.085, dy: 0.022 };
    const drag2 = { x0: 0.77, y0: 0.57, dx: -0.06, dy: 0.020 };

    const dragPos = (d, u) => ({
      x: d.x0 + d.dx * smooth(u),
      y: d.y0 + d.dy * Math.sin(Math.PI * Math.max(0, Math.min(1, u))),
    });

    if (frame <= 10) {
      const pos = dragPos(drag1, frame === 0 ? 0 : (frame - 1) / 8);
      if (frame === 0) fire('pointerdown', pos.x, pos.y, true);
      else if (frame <= 9) fire('pointermove', pos.x, pos.y, true);
      else fire('pointerup', dragPos(drag1, 1).x, dragPos(drag1, 1).y, false);
    } else if (frame >= 12 && frame <= 24) {
      const map = {
        12: ['hover', 0, 12],
        13: ['down', 0, 12],
        14: ['up', 0, 12],
        17: ['hover', 1, 17],
        18: ['down', 1, 17],
        19: ['up', 1, 17],
        22: ['hover', 2, 22],
        23: ['down', 2, 22],
        24: ['up', 2, 22],
      };
      const entry = map[frame];
      if (entry) {
        const kind = entry[0];
        const slotKey = entry[2];
        if (kind === 'hover') {
          const hit = pickTarget(slotKey);
          const rec = rememberPick(slotKey, hit);
          fire('pointermove', rec.x, rec.y, false);
        } else if (kind === 'down') {
          const hit = pickTarget(slotKey);
          const rec = rememberPick(slotKey, hit);
          fire('pointermove', rec.x, rec.y, false);
          fire('pointerdown', rec.x, rec.y, true);
        } else {
          const rec = rememberPick(slotKey, null);
          fire('pointerup', rec.x, rec.y, false);
        }
      } else {
        // Idle hover between clicks; keeps the reticle alive and lets the
        // runner's 120 ms click latch expire before the next beacon press.
        fire('pointermove', 0.5 + 0.10 * Math.sin(t * Math.PI * 2), 0.52 + 0.04 * Math.cos(t * Math.PI * 2), false);
      }
    } else if (frame >= 27 && frame <= 37) {
      const pos = dragPos(drag2, frame === 27 ? 0 : (frame - 28) / 8);
      if (frame === 27) fire('pointerdown', pos.x, pos.y, true);
      else if (frame <= 36) fire('pointermove', pos.x, pos.y, true);
      else fire('pointerup', dragPos(drag2, 1).x, dragPos(drag2, 1).y, false);
    } else {
      // Idle hover / settle (frames 11, 15, 16, 20, 21, 25, 26, 38..41).
      const hx = 0.5 + 0.09 * Math.sin(t * Math.PI * 2.0);
      const hy = 0.52 + 0.035 * Math.cos(t * Math.PI * 2.0);
      fire('pointermove', hx, hy, false);
    }

    if (typeof controller.render === 'function') controller.render();
  }`,
};
