// Blood Aura — demo clip spec 01: hero spatial stage.
// Frames the live #sim-shell / #sim-stage at 1280x720, then orbits the 6DoF
// spatial glass windows with pointer drags and hovers/focuses floating panels.

export default {
  id: '01-hero-spatial-stage',
  title: 'Everyday Horizon 6DoF Spatial OS',
  category: 'Spatial OS',
  summary: 'Unlimited floating translucent glass apps orbiting naturally in 70° FOV passthrough.',
  path: '/index.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 17,
  setupScript: `
    const frame = () => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
    const shell = document.getElementById('sim-shell');
    const stage = document.getElementById('sim-stage');
    const canvas = document.getElementById('sim-canvas');
    if (!shell || !stage || !canvas) return;

    // 1. Scroll the simulator shell cleanly to the center of the viewport.
    shell.scrollIntoView({ block: 'center', behavior: 'instant' });
    await frame();

    // 2. Click the Everyday Horizon mode button if present; otherwise use its
    //    canonical stage equivalent (Command Center / panoramic arc) cleanly.
    const allButtons = Array.from(document.querySelectorAll('button, [role="button"]'));
    const everydayBtn = allButtons.find((el) => {
      const text = (el.textContent || '').trim();
      const mode = el.getAttribute('data-mode') || '';
      return /everyday\\s*horizon/i.test(text) || /everyday[_-]?horizon/i.test(mode);
    });
    if (everydayBtn) {
      everydayBtn.click();
    } else {
      const commandBtn = document.querySelector('#mode-buttons [data-mode="command_center"]');
      if (commandBtn) commandBtn.click();
    }
    await frame();

    // 3. Nudge electrochromic dimming to level 1 (clear passthrough tint).
    const dim = document.getElementById('dim-slider');
    if (dim) {
      const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set;
      if (setter) setter.call(dim, '1');
      else dim.value = '1';
      dim.dispatchEvent(new Event('input', { bubbles: true }));
      dim.dispatchEvent(new Event('change', { bubbles: true }));
    }
    await frame();

    // 4. Keep the whole 660px stage framed below the fixed site nav instead of
    //    letting the tall shell (stage + deck) push the canvas under it.
    const navH = document.querySelector('.site-nav')?.getBoundingClientRect().height || 70;
    const rect0 = stage.getBoundingClientRect();
    const topTarget = Math.max(navH + 2, Math.round((window.innerHeight - rect0.height) / 2));
    window.scrollBy({ top: rect0.top - topTarget, behavior: 'instant' });
    if (stage.focus) {
      try { stage.focus({ preventScroll: true }); } catch { /* ignore */ }
    }
    await frame();
    await frame();

    // 5. Probe the live canvas with synthetic pointer moves to discover empty
    //    space (safe look-drag origin) and panel body points (hover/click).
    const rect = canvas.getBoundingClientRect();
    const pid = 11;
    const fire = (target, type, x, y, buttons) => {
      target.dispatchEvent(new PointerEvent(type, {
        bubbles: type !== 'pointerleave',
        cancelable: true,
        composed: true,
        clientX: x,
        clientY: y,
        pointerId: pid,
        pointerType: 'mouse',
        isPrimary: true,
        button: type === 'pointermove' && !buttons ? -1 : 0,
        buttons: buttons || 0,
      }));
    };

    const empties = [];
    const panels = [];
    for (let gy = 1; gy <= 9; gy += 1) {
      for (let gx = 1; gx <= 13; gx += 1) {
        const fx = gx / 14;
        const fy = gy / 10;
        const cx = rect.left + fx * rect.width;
        const cy = rect.top + fy * rect.height;
        fire(canvas, 'pointerleave', cx, cy, 0);
        fire(canvas, 'pointermove', cx, cy, 0);
        const cursor = canvas.style.cursor || 'default';
        if (cursor === 'default' || cursor === 'grab') empties.push({ x: fx, y: fy });
        else if (cursor === 'grabbing') panels.push({ x: fx, y: fy });
      }
    }
    fire(canvas, 'pointerleave', rect.left, rect.top, 0);

    // Safe look-drag origin: empty point nearest top-center of the stage.
    let dragStart = { x: 0.5, y: 0.08 };
    let best = Infinity;
    for (const p of empties) {
      const d = Math.hypot((p.x - 0.5) * 1.0, (p.y - 0.07) * 1.5);
      if (d < best) {
        best = d;
        dragStart = p;
      }
    }
    // Fallbacks if probing found nothing (e.g. renderer cursor not yet live).
    if (!empties.length) dragStart = { x: 0.5, y: 0.08 };

    // Left / center / right panel body hover targets.
    const clusters = [
      panels.filter((p) => p.x < 0.37),
      panels.filter((p) => p.x >= 0.37 && p.x <= 0.63),
      panels.filter((p) => p.x > 0.63),
    ];
    const targets = [];
    for (const list of clusters) {
      if (!list.length) continue;
      const mx = list.reduce((s, p) => s + p.x, 0) / list.length;
      const my = list.reduce((s, p) => s + p.y, 0) / list.length;
      let pick = list[0];
      let pickD = Infinity;
      for (const p of list) {
        const d = Math.hypot(p.x - mx, p.y - my);
        if (d < pickD) {
          pickD = d;
          pick = p;
        }
      }
      targets.push(pick);
    }
    if (!targets.length) {
      targets.push({ x: 0.28, y: 0.48 }, { x: 0.5, y: 0.46 }, { x: 0.72, y: 0.48 });
    }

    window.__heroClip = {
      dragStart,
      targets,
      state: { hovering: false, dragStarted: false, dragEnded: false, clicked: false, last: null },
    };
    window.__heroClipDebug = {
      emptyCount: empties.length,
      panelCount: panels.length,
      dragStart,
      targets,
      rect: { left: rect.left, top: rect.top, width: rect.width, height: rect.height },
    };
  `,
  stepScript: `(t, frame, total) => {
    const canvas = document.getElementById('sim-canvas');
    const clip = window.__heroClip;
    if (!canvas || !clip) return;
    const rect = canvas.getBoundingClientRect();
    if (!rect.width || !rect.height) return;
    const st = clip.state;
    const pid = 11;
    const clamp01 = (v) => Math.max(0, Math.min(1, v));
    const smooth = (v) => {
      const u = clamp01(v);
      return u * u * (3 - 2 * u);
    };
    const toClient = (p) => ({
      x: rect.left + p.x * rect.width,
      y: rect.top + p.y * rect.height,
    });
    const fire = (type, pt, buttons) => {
      canvas.dispatchEvent(new PointerEvent(type, {
        bubbles: true,
        cancelable: true,
        composed: true,
        clientX: pt.x,
        clientY: pt.y,
        pointerId: pid,
        pointerType: 'mouse',
        isPrimary: true,
        button: type === 'pointermove' && !buttons ? -1 : 0,
        buttons: buttons || 0,
      }));
    };

    const targets = clip.targets;
    const first = toClient(targets[0]);
    const mid = toClient(targets[Math.floor(targets.length / 2)]);
    const dragOrigin = toClient(clip.dragStart);

    const ORBIT_START = 0.08;
    const ORBIT_END = 0.62;

    if (t < ORBIT_START) {
      // Opening beat: hover the left panel so its glass highlight blooms.
      if (!st.hovering) {
        fire('pointermove', first, 0);
        st.hovering = true;
      }
      st.last = first;
      return;
    }

    if (t <= ORBIT_END) {
      // Smooth 6DoF orbit: drag empty space left -> right -> left -> home.
      const u = clamp01((t - ORBIT_START) / (ORBIT_END - ORBIT_START));
      if (!st.dragStarted) {
        fire('pointermove', dragOrigin, 0);
        fire('pointerdown', dragOrigin, 1);
        st.dragStarted = true;
        st.hovering = false;
      }
      const sweep = Math.sin(u * Math.PI * 2);
      const lift = Math.sin(u * Math.PI) * 10;
      const pt = {
        x: dragOrigin.x + 172 * sweep,
        y: dragOrigin.y - lift + 8 * Math.sin(u * Math.PI * 2),
      };
      fire('pointermove', pt, 1);
      st.last = pt;
      return;
    }

    if (!st.dragEnded) {
      // Release at the drag origin so the camera settles back to center.
      fire('pointermove', dragOrigin, 1);
      fire('pointerup', dragOrigin, 0);
      st.dragEnded = true;
      st.last = dragOrigin;
    }

    // Hover / focus parade across the floating panels.
    const H_START = ORBIT_END + 0.02;
    const p = clamp01((t - H_START) / (1 - H_START));
    const waypoints = [];
    if (targets.length >= 3) waypoints.push(targets[0], targets[1], targets[2], targets[1]);
    else if (targets.length === 2) waypoints.push(targets[0], targets[1], targets[1]);
    else waypoints.push(targets[0], targets[0]);
    const n = waypoints.length;
    const segPos = p * (n - 1);
    const idx = Math.min(n - 2, Math.floor(segPos));
    const local = smooth(segPos - idx);
    const a = toClient(waypoints[idx]);
    const b = toClient(waypoints[idx + 1]);
    const pt = { x: a.x + (b.x - a.x) * local, y: a.y + (b.y - a.y) * local };
    fire('pointermove', pt, 0);
    st.last = pt;

    // Click the center panel once to anchor OS focus on it.
    const clickThreshold = 0.30;
    if (!st.clicked && p >= clickThreshold) {
      const clickPt = toClient(targets[Math.min(1, targets.length - 1)]);
      fire('pointermove', clickPt, 0);
      fire('pointerdown', clickPt, 1);
      fire('pointerup', clickPt, 0);
      st.clicked = true;
      st.last = clickPt;
    }
  }`,
};
