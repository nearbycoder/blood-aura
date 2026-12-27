// Blood Aura — Video Capture Spec 19: Live Blood XR WASM: Aura Tabletop Chess (90Hz)
//
// Captures REAL live WebAssembly execution of ./xr/aura-tabletop.wasm through
// the production `mountLiveWasmRunner` lab, stepped at 90 Hz by `bxr_frame`.
// The runner's built-in Canvas 2D blitter draws every plane mesh with a
// radius clamped from its unit Y scale, which floods this board with 220 px
// additive halos. To keep the real WASM geometry readable, an additive-optics
// overlay renders the exact instances, meshes, transforms, colors and rings
// emitted by the WASM each frame (no geometry is invented), while the live
// runner's HUD, world tabs, controls and telemetry stay in place.
//
// Choreography (3.5 s @ 12 fps, 42 frames):
//   • 0.0–2.0 s  real pointer drag smoothly orbits the floating 8x8 board.
//   • 2.0–2.3 s  release, hover rings visit d3 / e3 / d4 / e2.
//   • 2.3–2.9 s  press e2, drag the pawn up the board (target ring tracks it).
//   • 2.9–3.5 s  release → magnetic snap moves e2→e4 inside the WASM, then
//                the reticle tours the new position around the landed pawn.

export default {
  id: '19-wasm-aura-tabletop',
  title: 'Live Blood XR WASM: Aura Tabletop Chess (90Hz)',
  category: 'Blood XR Worlds',
  summary: 'Spatial 8x8 holographic Chess & Checkers with bare-hand pinch lift and magnetic snap.',
  path: '/__studio.html?title=Aura+Tabletop+Chess+WASM',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 31,
  mountLab: {
    modulePath: './js/live-wasm-runner.js',
    exportName: 'mountLiveWasmRunner',
    options: { initialWorld: 'aura-tabletop' },
  },
  setupScript: `
    const ctrl = window.__studioController;
    await ctrl?.loadWorld?.('aura-tabletop');
    await new Promise((r) => setTimeout(r, 300));

    const root = ctrl.elements.rootEl;
    const canvas = ctrl.elements.canvas;
    const host = document.getElementById('studio-stage');

    // Fit the full live stage (header, world tabs, stage + HUD, controls) into 1280x720.
    host.style.width = '1240px';
    host.style.margin = '4px auto';
    document.documentElement.style.overflow = 'hidden';
    document.body.style.overflow = 'hidden';
    const fit = Math.max(0.5, Math.min(1, 712 / root.getBoundingClientRect().height));
    root.style.transformOrigin = 'top center';
    root.style.transform = 'scale(' + fit.toFixed(4) + ')';

    // Camera + layout constants shared by the overlay, pointer mapping and WASM input.
    const W = 960;
    const H = 600;
    const EYE_Y = 1.85;
    const ZOOM = 1.45;
    const OFFY = 10;
    const HERO_YAW = 0.20;
    const HERO_PITCH = -0.62;
    const START_YAW = -0.26;
    const START_PITCH = -0.7;

    const BOARD_Y = 0.95;
    const BOARD_Z = -1.1;
    const SQ = 0.08;
    const FOV_DEG = 70;

    // ── Real WASM input: route desktop pointer picking into the live session ──
    // (Eye pose stays at the runner's AR tabletop center so the WASM frustum culler
    //  keeps all 134 board entities live; the overlay camera is a virtual 3D view.)
    const session = ctrl.session;
    if (session) {
      const origStep = session.stepFrame.bind(session);
      session.stepFrame = function (opts) {
        return origStep(Object.assign({}, opts, {
          device: 'desktop',
          eyeX: 0, eyeY: 0.95, eyeZ: 0,
          yaw: 0, pitch: -0.5,
        }));
      };
    }

    // ── Overlay canvas (real WASM instances → additive-optics 2D stage) ──
    const overlay = document.createElement('canvas');
    overlay.width = W;
    overlay.height = H;
    overlay.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;display:block;pointer-events:none;';
    canvas.style.visibility = 'hidden';
    canvas.parentNode.insertBefore(overlay, canvas.nextSibling);
    const octx = overlay.getContext('2d');

    const clamp01 = (v) => (v < 0 ? 0 : v > 1 ? 1 : v);
    const clampN = (v, a, b) => (v < a ? a : v > b ? b : v);

    function rgba(c, a) {
      return 'rgba(' + Math.round(clamp01(c[0]) * 255) + ',' + Math.round(clamp01(c[1]) * 255) + ',' + Math.round(clamp01(c[2]) * 255) + ',' + a + ')';
    }

    function quatMat(q) {
      const x = q[0], y = q[1], z = q[2], w = q[3];
      return [
        1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
        2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
        2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
      ];
    }

    function makeCamera(yaw, pitch) {
      const cy = Math.cos(yaw / 2), sy = Math.sin(yaw / 2);
      const cp = Math.cos(pitch / 2), sp = Math.sin(pitch / 2);
      const qx = cy * sp, qy = sy * cp, qz = -sy * sp, qw = cy * cp;
      const rot = quatMat([qx, qy, qz, qw]);
      const focal = (H / 2) / Math.tan((FOV_DEG * Math.PI / 180) / 2) * ZOOM;
      return { rot, focal, cx: W / 2, cy: H / 2 + OFFY, ex: 0, ey: EYE_Y, ez: 0 };
    }

    function makeProjector(cam) {
      const r = cam.rot;
      return function (wx, wy, wz) {
        const dx = wx - cam.ex, dy = wy - cam.ey, dz = wz - cam.ez;
        const vx = r[0] * dx + r[3] * dy + r[6] * dz;
        const vy = r[1] * dx + r[4] * dy + r[7] * dz;
        const viewZ = r[2] * dx + r[5] * dy + r[8] * dz;
        const depth = -viewZ;
        if (!(depth > 0.08)) return null;
        return { x: cam.cx + (vx * cam.focal) / depth, y: cam.cy - (vy * cam.focal) / depth, depth, k: cam.focal / depth };
      };
    }

    // Runner pointer → board mapping. With the AR eye at tabletop height, the WASM
    // cursor_board() maps NDC directly across the board plane: x = ndcX*0.32,
    // z = BOARD_Z - ndcY*0.32. These helpers invert and visualize that exact mapping.
    function squareToNorm(sq) {
      const rank = sq >> 3, file = sq & 7;
      const wx = (file - 3.5) * SQ;
      const wz = BOARD_Z + (3.5 - rank) * SQ;
      const ndcX = wx / 0.32;
      const ndcY = -(wz - BOARD_Z) / 0.32;
      return { nx: (ndcX + 1) / 2, ny: (1 - ndcY) / 2 };
    }

    // Overlay pixel where the pointer's direct board mapping lands under the virtual camera.
    function pointerBoardPixel(nx, ny) {
      const ndcX = nx * 2 - 1;
      const ndcY = 1 - ny * 2;
      const wx = ndcX * 0.32;
      const wz = BOARD_Z - ndcY * 0.32;
      const tel = ctrl.getTelemetry();
      const p = makeProjector(makeCamera(tel.yaw, tel.pitch))(wx, BOARD_Y + 0.012, wz);
      return p ? { x: p.x, y: p.y } : { x: -999, y: -999 };
    }

    // ── Ray-traced additive-optics renderer for the real WASM frame ──
    function traceTriangles(path, mesh, proj) {
      const idx = mesh.indices;
      for (let t = 0; t + 2 < idx.length; t += 3) {
        const a = proj[idx[t]], b = proj[idx[t + 1]], c = proj[idx[t + 2]];
        if (!a || !b || !c) continue;
        path.moveTo(a.x, a.y);
        path.lineTo(b.x, b.y);
        path.lineTo(c.x, c.y);
        path.closePath();
      }
    }

    function traceEdges(path, mesh, proj) {
      const edges = mesh.edges;
      for (let e = 0; e + 1 < edges.length; e += 2) {
        const a = proj[edges[e]], b = proj[edges[e + 1]];
        if (!a || !b) continue;
        path.moveTo(a.x, a.y);
        path.lineTo(b.x, b.y);
      }
    }

    function drawBackdrop(tel, cam, project) {
      octx.globalCompositeOperation = 'source-over';
      octx.globalAlpha = 1;
      const bg = octx.createRadialGradient(W * 0.5, H * 0.46, 30, W * 0.5, H * 0.5, 620);
      bg.addColorStop(0, '#0c1228');
      bg.addColorStop(0.45, '#070a18');
      bg.addColorStop(1, '#020308');
      octx.fillStyle = bg;
      octx.fillRect(0, 0, W, H);

      octx.globalCompositeOperation = 'lighter';
      const gCrimson = octx.createRadialGradient(110, 330, 0, 110, 330, 380);
      gCrimson.addColorStop(0, 'rgba(255,44,92,0.17)');
      gCrimson.addColorStop(0.55, 'rgba(255,44,92,0.05)');
      gCrimson.addColorStop(1, 'rgba(255,44,92,0)');
      octx.fillStyle = gCrimson;
      octx.fillRect(0, 60, 560, 540);

      const gCyan = octx.createRadialGradient(850, 320, 0, 850, 320, 380);
      gCyan.addColorStop(0, 'rgba(56,170,255,0.16)');
      gCyan.addColorStop(0.55, 'rgba(56,170,255,0.05)');
      gCyan.addColorStop(1, 'rgba(56,170,255,0)');
      octx.fillStyle = gCyan;
      octx.fillRect(400, 60, 560, 540);

      // Soft volumetric pool beneath the floating tabletop.
      const under = project(0, BOARD_Y - 0.05, BOARD_Z) || { x: W / 2, y: H * 0.58 };
      const uy = under.y + 26;
      octx.save();
      octx.translate(W / 2, uy);
      octx.scale(1, 0.3);
      const gUnder = octx.createRadialGradient(0, 0, 20, 0, 0, 430);
      gUnder.addColorStop(0, 'rgba(255,138,163,0.20)');
      gUnder.addColorStop(0.45, 'rgba(120,150,255,0.09)');
      gUnder.addColorStop(1, 'rgba(0,0,0,0)');
      octx.fillStyle = gUnder;
      octx.beginPath();
      octx.arc(0, 0, 430, 0, Math.PI * 2);
      octx.fill();
      octx.restore();

      // Faint perspective floor grid for spatial depth.
      octx.strokeStyle = 'rgba(150,170,255,0.055)';
      octx.lineWidth = 1;
      octx.beginPath();
      const horizon = uy - 46;
      for (let i = 0; i <= 9; i += 1) {
        const s = i / 9;
        const xTop = W / 2 + (s - 0.5) * 150;
        const xBot = W / 2 + (s - 0.5) * 1180;
        octx.moveTo(xTop, horizon);
        octx.lineTo(xBot, H + 20);
      }
      for (let j = 0; j < 4; j += 1) {
        const t = j / 3;
        const y = horizon + 28 + (H - horizon) * t * t * 0.92;
        octx.moveTo(60, y);
        octx.lineTo(W - 60, y);
      }
      octx.stroke();
    }

    function drawInstances(tel, project) {
      const frame = tel.lastFrame;
      const s = ctrl.session;
      if (!frame || !s || !frame.instances) return;
      const items = [];

      for (let i = 0; i < frame.instances.length; i += 1) {
        const inst = frame.instances[i];
        const mesh = s.meshes[inst.meshId];
        if (!mesh || !mesh.vertices || !mesh.vertexCount) continue;
        const pos = inst.position;
        const sc = inst.scale;
        const rot = quatMat(inst.rotation || [0, 0, 0, 1]);
        const verts = mesh.vertices;
        const vc = mesh.vertexCount;
        const proj = new Array(vc);
        let sumDepth = 0;
        let cnt = 0;
        for (let v = 0; v < vc; v += 1) {
          const b = v * 8;
          const vx = verts[b] * sc[0], vy = verts[b + 1] * sc[1], vz = verts[b + 2] * sc[2];
          const wx = rot[0] * vx + rot[1] * vy + rot[2] * vz + pos[0];
          const wy = rot[3] * vx + rot[4] * vy + rot[5] * vz + pos[1];
          const wz = rot[6] * vx + rot[7] * vy + rot[8] * vz + pos[2];
          const p = project(wx, wy, wz);
          proj[v] = p;
          if (p) { sumDepth += p.depth; cnt += 1; }
        }
        if (!cnt) continue;
        const center = project(pos[0], pos[1] + (mesh.bounds.max[1] + mesh.bounds.min[1]) * 0.5 * sc[1], pos[2]);
        if (!center) continue;
        const bnd = mesh.bounds;
        const worldR = Math.max(
          Math.abs(bnd.max[0] * sc[0]), Math.abs(bnd.min[0] * sc[0]),
          Math.abs(bnd.max[1] * sc[1]), Math.abs(bnd.min[1] * sc[1]),
          Math.abs(bnd.max[2] * sc[2]), Math.abs(bnd.min[2] * sc[2]),
        );
        items.push({
          inst, mesh, proj, depth: sumDepth / cnt, center,
          radiusPx: worldR * center.k,
          color: inst.color || [1, 1, 1, 1],
        });
      }
      items.sort((a, b) => b.depth - a.depth);

      octx.globalCompositeOperation = 'lighter';
      for (let i = 0; i < items.length; i += 1) {
        const it = items[i];
        const c = it.color;
        const lit = [clamp01(c[0] * 1.24 + 0.008), clamp01(c[1] * 1.24 + 0.008), clamp01(c[2] * 1.24 + 0.008)];
        const mesh = it.mesh;
        const id = mesh.id;
        const r = it.radiusPx;

        if (id === 0) {
          // Real plane tiles + capture-tray bases.
          const path = new Path2D();
          traceTriangles(path, mesh, it.proj);
          const big = r > 0.2;
          octx.fillStyle = rgba(lit, big ? 0.34 : 0.46);
          octx.fill(path);
          if (!big) {
            octx.strokeStyle = rgba(lit, 0.32);
            octx.lineWidth = 0.8;
            octx.stroke(path);
          }
        } else if (id === 1 || id === 2) {
          // Real etched light-square frames, outer rim and tray rims.
          const path = new Path2D();
          traceTriangles(path, mesh, it.proj);
          const big = r > 0.22;
          octx.save();
          if (big) {
            octx.shadowColor = rgba(lit, 0.75);
            octx.shadowBlur = id === 2 ? 9 : 6;
          }
          octx.fillStyle = rgba(lit, big ? 0.5 : 0.52);
          octx.fill(path);
          octx.restore();
          if (big) {
            const edge = new Path2D();
            traceEdges(edge, mesh, it.proj);
            octx.strokeStyle = rgba([clamp01(lit[0] + 0.2), clamp01(lit[1] + 0.2), clamp01(lit[2] + 0.2)], 0.32);
            octx.lineWidth = 0.8;
            octx.stroke(edge);
          }
        } else if (id === 3 || id === 4) {
          // Real WASM hover / select / target rings.
          const path = new Path2D();
          traceTriangles(path, mesh, it.proj);
          octx.save();
          octx.shadowColor = rgba(lit, 1);
          octx.shadowBlur = 14;
          octx.fillStyle = rgba([clamp01(lit[0] + 0.15), clamp01(lit[1] + 0.15), clamp01(lit[2] + 0.15)], 0.95);
          octx.fill(path);
          octx.restore();
        } else {
          // Real holographic chess pieces (faceted additive prisms).
          const cx = it.center.x, cy = it.center.y;
          const haloR = Math.max(12, r * 2.6 + 8);
          const halo = octx.createRadialGradient(cx, cy - r * 0.2, 0, cx, cy - r * 0.2, haloR);
          halo.addColorStop(0, rgba(lit, 0.18));
          halo.addColorStop(0.4, rgba(lit, 0.07));
          halo.addColorStop(1, rgba(lit, 0));
          octx.fillStyle = halo;
          octx.beginPath();
          octx.arc(cx, cy - r * 0.2, haloR, 0, Math.PI * 2);
          octx.fill();

          const body = new Path2D();
          traceTriangles(body, mesh, it.proj);
          const pale = [clamp01(lit[0] * 0.85 + 0.05), clamp01(lit[1] * 0.85 + 0.05), clamp01(lit[2] * 0.85 + 0.05)];
          octx.fillStyle = rgba(pale, 0.15);
          octx.fill(body);

          const edges = new Path2D();
          traceEdges(edges, mesh, it.proj);
          octx.save();
          octx.shadowColor = rgba(lit, 0.8);
          octx.shadowBlur = 3.5;
          octx.strokeStyle = rgba(lit, 0.82);
          octx.lineWidth = clampN(r * 0.04, 0.75, 1.25);
          octx.lineJoin = 'round';
          octx.stroke(edges);
          octx.restore();
        }
      }
    }

    function drawReticle(tel, cam) {
      const p = pointerBoardPixel(tel.pointerX, tel.pointerY);
      if (p.x < -20 || p.x > W + 20 || p.y < -20 || p.y > H + 20) return;
      const down = Boolean(tel.pointerDown);
      const r = down ? 15 : 11;
      octx.globalCompositeOperation = 'lighter';
      octx.save();
      octx.shadowColor = 'rgba(255,138,163,0.95)';
      octx.shadowBlur = down ? 16 : 10;
      octx.strokeStyle = down ? 'rgba(255,255,255,0.98)' : 'rgba(255,190,205,0.92)';
      octx.lineWidth = down ? 2.4 : 1.7;
      octx.beginPath();
      octx.arc(p.x, p.y, r, 0, Math.PI * 2);
      octx.moveTo(p.x - r - 7, p.y); octx.lineTo(p.x - r + 2, p.y);
      octx.moveTo(p.x + r - 2, p.y); octx.lineTo(p.x + r + 7, p.y);
      octx.moveTo(p.x, p.y - r - 7); octx.lineTo(p.x, p.y - r + 2);
      octx.moveTo(p.x, p.y + r - 2); octx.lineTo(p.x, p.y + r + 7);
      octx.stroke();
      if (down) {
        octx.fillStyle = 'rgba(255,180,195,0.30)';
        octx.beginPath();
        octx.arc(p.x, p.y, 4.5, 0, Math.PI * 2);
        octx.fill();
      }
      octx.restore();
    }

    function drawOverlay() {
      const tel = ctrl.getTelemetry();
      if (!tel || !tel.loaded || !tel.lastFrame) return;
      const cam = makeCamera(tel.yaw, tel.pitch);
      const project = makeProjector(cam);
      drawBackdrop(tel, cam, project);
      drawInstances(tel, project);

      // Gentle vignette to keep focus on the holographic board.
      octx.globalCompositeOperation = 'source-over';
      const vig = octx.createRadialGradient(W / 2, H * 0.52, 240, W / 2, H * 0.52, 640);
      vig.addColorStop(0, 'rgba(0,0,0,0)');
      vig.addColorStop(1, 'rgba(0,0,0,0.5)');
      octx.fillStyle = vig;
      octx.fillRect(0, 0, W, H);

      drawReticle(tel, cam);
      octx.globalCompositeOperation = 'source-over';
    }

    // Draw after the runner's own RAF so the overlay always shows the newest WASM frame.
    function overlayLoop() {
      try { drawOverlay(); } catch (err) { /* keep the capture resilient */ }
      requestAnimationFrame(overlayLoop);
    }
    requestAnimationFrame(overlayLoop);

    // ── Real pointer event choreography helpers ──
    function fire(type, nx, ny, buttons) {
      const r = canvas.getBoundingClientRect();
      const ev = new PointerEvent(type, {
        bubbles: true,
        cancelable: true,
        composed: true,
        pointerId: 1,
        pointerType: 'mouse',
        isPrimary: true,
        button: 0,
        buttons: buttons,
        clientX: r.left + nx * r.width,
        clientY: r.top + ny * r.height,
      });
      canvas.dispatchEvent(ev);
    }

    function fireAtSquare(sq, type, buttons) {
      const n = squareToNorm(sq);
      fire(type, n.nx, n.ny, buttons);
      return n;
    }

    // One-shot drag to a target orbit pose (used only during setup).
    function setView(targetYaw, targetPitch) {
      const r = canvas.getBoundingClientRect();
      const cur = ctrl.getTelemetry();
      const dxPx = -(targetYaw - cur.yaw) / 0.0065;
      const dyPx = (targetPitch - cur.pitch) / 0.0052;
      const sx = 0.5, sy = 0.5;
      const ex = sx + dxPx / r.width;
      const ey = sy + dyPx / r.height;
      fire('pointerdown', sx, sy, 1);
      fire('pointermove', ex, ey, 1);
      fire('pointerup', ex, ey, 0);
      ctrl.render?.();
    }

    // Continuous orbit step: keeps the pointer held across frames so no stray click fires.
    function orbitDrag(targetYaw, targetPitch, pressed) {
      const cur = ctrl.getTelemetry();
      if (!pressed) {
        fire('pointerdown', 0.5, 0.5, 1);
      }
      const t = ctrl.getTelemetry();
      const r = canvas.getBoundingClientRect();
      const dxPx = -(targetYaw - t.yaw) / 0.0065;
      const dyPx = (targetPitch - t.pitch) / 0.0052;
      const nx = clampN(t.pointerX + dxPx / r.width, 0.04, 0.96);
      const ny = clampN(t.pointerY + dyPx / r.height, 0.04, 0.96);
      fire('pointermove', nx, ny, 1);
    }

    function orbitRelease() {
      const t = ctrl.getTelemetry();
      fire('pointerup', t.pointerX, t.pointerY, 0);
    }

    window.__tt = {
      fire, fireAtSquare, setView, orbitDrag, orbitRelease,
      squareToNorm, pointerBoardPixel,
      state: { pressed: false, released: false },
    };

    // Opening pose: three-quarter hero view looking down at the floating board.
    setView(START_YAW, START_PITCH);
    await new Promise((r) => setTimeout(r, 180));
    ctrl.render?.();
  `,
  stepScript: `async (t, frame, total) => {
    const tt = window.__tt;
    const ctrl = window.__studioController;
    if (!tt || !ctrl) return;

    const HERO_YAW = 0.20;
    const HERO_PITCH = -0.62;
    const START_YAW = -0.26;
    const START_PITCH = -0.7;
    const ease = (x) => (x < 0.5 ? 2 * x * x : 1 - Math.pow(-2 * x + 2, 2) / 2);

    // ── Phase 1 (frames 0..22): continuous real pointer drag orbits the board ──
    if (frame <= 22) {
      const u = ease(frame / 22);
      const yaw = START_YAW + (HERO_YAW - START_YAW) * u;
      const pitch = START_PITCH + (HERO_PITCH - START_PITCH) * u;
      tt.orbitDrag(yaw, pitch, tt.state.pressed);
      tt.state.pressed = true;
      return;
    }

    // Release the orbit hold once, at the hero pose.
    if (!tt.state.released) {
      tt.orbitRelease();
      tt.state.pressed = false;
      tt.state.released = true;
      await new Promise((r) => setTimeout(r, 140));
    }

    // ── Phase 2 (frames 23..41): hover rings, pick up e2, drag to e4, magnetic snap ──
    const press = (sq) => tt.fireAtSquare(sq, 'pointerdown', 1);
    const release = (sq) => tt.fireAtSquare(sq, 'pointerup', 0);

    if (frame === 23) {
      tt.fireAtSquare(19, 'pointermove', 0); // d3
    } else if (frame === 24) {
      tt.fireAtSquare(20, 'pointermove', 0); // e3
    } else if (frame === 25) {
      tt.fireAtSquare(27, 'pointermove', 0); // d4
    } else if (frame === 26) {
      tt.fireAtSquare(20, 'pointermove', 0); // e3
    } else if (frame === 27) {
      tt.fireAtSquare(12, 'pointermove', 0); // e2 — cyan pawn, hover ring
    } else if (frame === 28) {
      // Press the cyan pawn on e2: real WASM pointer grab lifts it off the board.
      press(12);
    } else if (frame >= 29 && frame <= 33) {
      // Drag toward e4 without rotating the orbit camera: release/tap/move/tap keeps
      // the WASM button continuously held while the cursor glides up the board.
      const k = (frame - 28) / 5;
      const a = tt.squareToNorm(12);
      const b = tt.squareToNorm(28);
      const nx = a.nx + (b.nx - a.nx) * k;
      const ny = a.ny + (b.ny - a.ny) * k;
      const tel = ctrl.getTelemetry();
      tt.fire('pointerup', tel.pointerX, tel.pointerY, 0);
      tt.fire('pointermove', nx, ny, 0);
      tt.fire('pointerdown', nx, ny, 1);
    } else if (frame === 34) {
      // Release on e4; the WASM snaps e2→e4 once the click window drains.
      tt.fire('pointerup', tt.squareToNorm(28).nx, tt.squareToNorm(28).ny, 0);
      await new Promise((r) => setTimeout(r, 190));
      tt.fire('pointermove', tt.squareToNorm(28).nx, tt.squareToNorm(28).ny, 0);
    } else if (frame === 35) {
      tt.fireAtSquare(28, 'pointermove', 0); // e4 — landed pawn
    } else if (frame === 36) {
      tt.fireAtSquare(29, 'pointermove', 0); // f4
    } else if (frame === 37) {
      tt.fireAtSquare(36, 'pointermove', 0); // e5
    } else if (frame === 38) {
      tt.fireAtSquare(35, 'pointermove', 0); // d5
    } else if (frame === 39) {
      tt.fireAtSquare(36, 'pointermove', 0); // e5
    } else if (frame === 40) {
      tt.fireAtSquare(37, 'pointermove', 0); // f5
    } else {
      tt.fireAtSquare(30, 'pointermove', 0); // g4
    }
  }`,
};
