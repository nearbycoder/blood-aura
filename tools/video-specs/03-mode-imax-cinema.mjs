// 03 — IMAX 200-Inch Private Cinema: Blood Aura Stage
// Switches the live playground to IMAX Cinema, sweeps electrochromic dimming
// 2 → 5 across the first second for a full cinema blackout, then holds a
// slow curved-theater orbit with subtle head sway.

export default {
  id: '03-mode-imax-cinema',
  title: 'IMAX 200-Inch Private Cinema',
  category: 'Cinema & Audio',
  summary: '42° curved theater canvas at 4.9 m virtual distance with level 5 electrochromic blackout.',
  path: '/index.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 800,
  posterFrameIndex: 24,
  setupScript: `
    const html = document.documentElement;
    html.style.scrollBehavior = 'auto';
    const shell = document.getElementById('sim-shell');
    if (!shell) throw new Error('Missing #sim-shell');
    shell.scrollIntoView({ behavior: 'auto', block: 'center', inline: 'center' });

    const modeBtn = document.querySelector('#mode-buttons [data-mode="imax_cinema"]');
    if (!modeBtn) throw new Error('Missing IMAX Cinema mode button');
    modeBtn.click();

    const slider = document.getElementById('dim-slider');
    if (!slider) throw new Error('Missing #dim-slider');
    slider.value = '5';
    slider.dispatchEvent(new Event('input', { bubbles: true }));

    const waitFrames = (n) => new Promise((resolve) => {
      let left = n;
      const tick = () => (--left <= 0 ? resolve() : requestAnimationFrame(tick));
      requestAnimationFrame(tick);
    });

    // Wait for the world/UI to flush and confirm IMAX mode + level 5 blackout.
    for (let i = 0; i < 12; i += 1) {
      await waitFrames(2);
      const api = window.__bloodAura;
      const modeOk = shell.dataset.mode === 'imax_cinema';
      const dimOk = Number(slider.value) === 5 && (!api || api.world.dimming === 5);
      const worldOk = !api || (api.world.mode === 'imax_cinema' && api.world.layout === 'cinema_hero');
      if (modeOk && dimOk && worldOk) break;
      if (i === 11) throw new Error('IMAX Cinema mode failed to engage at dimming level 5');
    }

    // Let the reveal transition finish before the frame loop starts.
    const revealStarted = performance.now();
    while (!shell.classList.contains('is-visible') && performance.now() - revealStarted < 1200) {
      await waitFrames(1);
    }
    await new Promise((resolve) => setTimeout(resolve, 920));

    if (window.__bloodAura && window.__bloodAura.simStage) {
      const stage = window.__bloodAura.simStage;
      stage.look.yaw = -0.22;
      stage.look.pitch = 0.035;
    }

    // Re-center scroll after layout settles, then frame the spatial stage just
    // below the fixed nav so the IMAX canvas is fully visible.
    shell.scrollIntoView({ behavior: 'auto', block: 'center', inline: 'center' });
    await waitFrames(3);
    const stageEl = document.getElementById('sim-stage');
    if (stageEl) {
      const stageTop = stageEl.getBoundingClientRect().top;
      window.scrollBy(0, stageTop - 58);
    }
    await waitFrames(3);
  `,
  stepScript: `(t, frame, total) => {
    const api = window.__bloodAura;
    const canvas = document.getElementById('sim-canvas');
    const slider = document.getElementById('dim-slider');
    if (!canvas || !slider) return;

    const state = window.__spec03 || (window.__spec03 = { level: 5 });
    const clamp = (n, lo, hi) => Math.min(hi, Math.max(lo, n));
    const elapsed = t * 3.5; // seconds into the 3.5 s clip

    // Sweep the electrochromic lens 2 → 5 across the first second (12 fps steps).
    let level;
    if (elapsed < 1.0) {
      level = Math.min(5, 2 + Math.floor(elapsed * 3 + 0.0001));
    } else {
      level = 5;
    }
    if (level !== state.level || Number(slider.value) !== level) {
      state.level = level;
      slider.value = String(level);
      slider.dispatchEvent(new Event('input', { bubbles: true }));
    }

    // Gently pan the curved IMAX stage during the dim sweep, then settle
    // into a held cinema blackout with subtle head sway.
    let yaw;
    let pitch;
    if (elapsed < 1.0) {
      const p = clamp(elapsed / 1.0, 0, 1);
      const eased = p * p * (3 - 2 * p);
      yaw = -0.22 + 0.28 * eased;
      pitch = 0.035 - 0.045 * eased;
    } else {
      const s = elapsed - 1.0;
      yaw = 0.06 + Math.sin(s * 1.65) * 0.05;
      pitch = -0.01 + Math.sin(s * 2.15 + 0.7) * 0.02;
    }
    if (api && api.simStage && api.simStage.look) {
      api.simStage.look.yaw = yaw;
      api.simStage.look.pitch = pitch;
    }

    // Feed pointer parallax so lighting and reflections drift with the pan/head sway.
    const rect = canvas.getBoundingClientRect();
    if (rect.width > 0 && rect.height > 0) {
      const nx = clamp(yaw / 0.35, -1, 1) * 0.75;
      const ny = clamp(pitch / 0.12, -1, 1) * 0.5;
      const x = rect.left + rect.width * (0.5 + nx * 0.38);
      const y = rect.top + rect.height * (0.5 - ny * 0.28);
      const opts = {
        bubbles: true,
        cancelable: true,
        composed: true,
        pointerId: 7,
        pointerType: 'mouse',
        isPrimary: true,
        buttons: 0,
      };
      const prev = state.pointer || { x, y };
      const px = prev.x + (x - prev.x) * 0.55;
      const py = prev.y + (y - prev.y) * 0.55;
      canvas.dispatchEvent(new PointerEvent('pointermove', { ...opts, clientX: px, clientY: py }));
      state.pointer = { x: px, y: py };
    }

    if (frame === total - 1) {
      // Start the next run clean if the same page is reused.
      state.level = 5;
      state.pointer = null;
    }
  }`,
};
