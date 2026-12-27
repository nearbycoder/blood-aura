// 02 — Studio Focus Curved Workspace: Blood Aura Stage
// Switches the live playground to Studio Focus (Focus Pod), opens the panel
// inspector on the primary window, then sweeps its curvature slider while
// orbiting the spatial canvas to show the curved ergonomic workspace.

export default {
  id: '02-mode-studio-focus',
  title: 'Studio Focus Curved Workspace',
  category: 'Spatial OS',
  summary: 'Curved multi-panel workstation with electrochromic level 2 glare reduction and 90Hz clarity.',
  path: '/index.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 800,
  posterFrameIndex: 22,
  setupScript: `
    const html = document.documentElement;
    html.style.scrollBehavior = 'auto';
    const shell = document.getElementById('sim-shell');
    if (!shell) throw new Error('Missing #sim-shell');
    shell.scrollIntoView({ behavior: 'auto', block: 'center', inline: 'center' });

    const waitFrames = (n) => new Promise((resolve) => {
      let left = n;
      const tick = () => (--left <= 0 ? resolve() : requestAnimationFrame(tick));
      requestAnimationFrame(tick);
    });

    // Studio Focus maps to the Focus Pod preset in #mode-buttons.
    const modeButtons = Array.from(document.querySelectorAll('#mode-buttons [data-mode]'));
    const studioFocusBtn =
      modeButtons.find((b) => b.dataset.mode === 'studio_focus') ||
      modeButtons.find((b) => /studio\\s*focus/i.test(b.textContent || '')) ||
      modeButtons.find((b) => b.dataset.mode === 'focus_pod') ||
      modeButtons.find((b) => /focus/i.test(b.textContent || ''));
    if (!studioFocusBtn) throw new Error('Missing Studio Focus mode button in #mode-buttons');
    studioFocusBtn.click();
    await waitFrames(2);

    // Stage the capture viewport: keep the whole live stage, the mode deck and
    // the panel inspector in frame together so the curved workspace is visible.
    const style = document.createElement('style');
    style.id = 'spec02-focus-frame';
    style.textContent = [
      '#sim-shell .sim-stage { height: 420px !important; }',
      '#sim-shell .sim-deck { padding: 12px 18px !important; gap: 10px !important; }',
      '#sim-shell .deck-row.deck-dock { display: none !important; }',
      '#sim-shell .deck-block-dim, #sim-shell .deck-block-hz { display: none !important; }',
      '#sim-shell .deck-block-modes { flex: 0 0 auto !important; flex-direction: row !important; align-items: center !important; gap: 14px !important; }',
    ].join('\\n');
    document.head.appendChild(style);

    // Balanced level-2 electrochromic glare reduction with 90Hz clarity.
    const dim = document.getElementById('dim-slider');
    if (dim) {
      dim.value = '2';
      dim.dispatchEvent(new Event('input', { bubbles: true }));
    }
    await waitFrames(3);

    const api = window.__bloodAura;
    if (!api || !api.world || !api.simStage) {
      await waitFrames(4);
    }
    const live = window.__bloodAura;
    const stage = live?.simStage;
    const world = live?.world;
    if (!stage || !world) throw new Error('Blood Aura stage did not boot');

    // Select the focused window by clicking its rendered glass panel so the
    // panel inspector opens on the primary workspace.
    const canvas = document.getElementById('sim-canvas');
    const rect = canvas?.getBoundingClientRect();
    const focusId = world.focusId || world.windows.find((w) => !w.parked)?.id;
    const hits = stage.renderer?.hits?.windows || [];
    const target =
      hits.find((h) => h.id === focusId) ||
      hits[hits.length - 1];
    let selected = false;
    if (canvas && rect && target) {
      const hitTest = stage.renderer.hitTest(target.center.x, target.center.y);
      if (hitTest && hitTest.id === target.id && hitTest.type === 'panel') {
        const clientX = rect.left + target.center.x;
        const clientY = rect.top + target.center.y;
        const base = {
          bubbles: true,
          cancelable: true,
          composed: true,
          pointerId: 11,
          pointerType: 'mouse',
          isPrimary: true,
          button: 0,
          buttons: 1,
          clientX,
          clientY,
        };
        canvas.dispatchEvent(new PointerEvent('pointermove', { ...base, buttons: 0 }));
        canvas.dispatchEvent(new PointerEvent('pointerdown', base));
        canvas.dispatchEvent(new PointerEvent('pointerup', { ...base, buttons: 0 }));
        selected = true;
      }
    }
    if (!selected && target) {
      world.setFocus(target.id);
      live.ui?.scheduleUpdate?.();
    }
    await waitFrames(3);

    // Confirm inspector is live and start from the mode's gentle resting angle.
    const inspector = document.getElementById('panel-inspector');
    const slider = document.getElementById('insp-curve');
    if (inspector?.classList.contains('is-disabled')) {
      const focused = world.windows.find((w) => w.id === world.focusId);
      if (focused) {
        world.setFocus(focused.id);
        live.ui?.scheduleUpdate?.();
      }
    }
    if (slider && !slider.disabled) {
      slider.value = '12';
      slider.dispatchEvent(new Event('input', { bubbles: true }));
    }

    // Frame the primary panel inside the wide stage with the two side panels
    // visible so the curved multi-panel workstation reads clearly.
    const setInspector = (id, value) => {
      const input = document.getElementById(id);
      if (input && !input.disabled) {
        input.value = value;
        input.dispatchEvent(new Event('input', { bubbles: true }));
      }
    };
    setInspector('insp-width', '1.7');
    setInspector('insp-depth', '3.8');

    // Let the dimming toast fade so the clip opens on a clean stage.
    await new Promise((resolve) => setTimeout(resolve, 3500));

    if (stage.look) {
      stage.look.yaw = -0.34;
      stage.look.pitch = 0.02;
    }
    // Re-center scroll after layout settles so the whole stage + inspector stays in frame.
    shell.scrollIntoView({ behavior: 'auto', block: 'center', inline: 'center' });
    await waitFrames(2);
    const shellTop = shell.getBoundingClientRect().top + window.scrollY;
    window.scrollTo({ top: Math.max(0, shellTop - 78), behavior: 'auto' });
    await waitFrames(3);
  `,
  stepScript: `(t, frame, total) => {
    const api = window.__bloodAura;
    const canvas = document.getElementById('sim-canvas');
    if (!canvas) return;
    const state = window.__spec02 || (window.__spec02 = { pointer: null });

    const clamp = (n, lo, hi) => Math.min(hi, Math.max(lo, n));
    const easeInOut = (x) => (x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2);
    const tt = clamp(t, 0, 1);

    // Smoothly bend the inspected primary panel from rest to a deep 52° curve.
    const bendT = easeInOut(clamp(tt / 0.84, 0, 1));
    const curveDeg = Math.round(12 + 40 * bendT);
    const slider = document.getElementById('insp-curve');
    if (slider && !slider.disabled) {
      const next = String(curveDeg);
      if (slider.value !== next) {
        slider.value = next;
        slider.dispatchEvent(new Event('input', { bubbles: true }));
      }
    }

    // Orbit the spatial canvas left -> right with a gentle pitch bob.
    const e = easeInOut(tt);
    const yaw = -0.34 + 0.68 * e;
    const pitch = 0.02 + 0.07 * Math.sin(Math.PI * tt) - 0.025 * e;
    if (api && api.simStage && api.simStage.look) {
      api.simStage.look.yaw = yaw;
      api.simStage.look.pitch = pitch;
    }

    // Feed subtle pointer parallax so room lighting and glass sheen drift too.
    const rect = canvas.getBoundingClientRect();
    if (rect.width > 0 && rect.height > 0) {
      const nx = Math.sin((tt - 0.5) * Math.PI * 1.15) * 0.72;
      const ny = Math.cos(Math.PI * tt) * 0.4;
      const x = rect.left + rect.width * (0.5 + nx * 0.4);
      const y = rect.top + rect.height * (0.5 + ny * 0.28);
      const opts = { bubbles: true, cancelable: true, composed: true, pointerId: 7, pointerType: 'mouse', isPrimary: true, clientX: x, clientY: y };
      const prev = state.pointer || { x, y };
      const px = prev.x + (x - prev.x) * 0.6;
      const py = prev.y + (y - prev.y) * 0.6;
      canvas.dispatchEvent(new PointerEvent('pointermove', { ...opts, buttons: 0, clientX: px, clientY: py }));
      state.pointer = { x: px, y: py };
    }

    if (frame === total - 1) {
      state.pointer = null;
    }
  }`,
};
