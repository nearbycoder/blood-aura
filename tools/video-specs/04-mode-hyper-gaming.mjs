// 04 — 120Hz Hyper Gaming Cockpit: Blood Aura Stage
// Switches the live playground to Hyper Gaming @ 120Hz so the gaming HUD
// (FPS, 120 Hz, X1S 3ms, feeds, gamepad) lights up, orbits the spatial canvas
// and flips the glass theme to Neon Arcade mid-clip.

export default {
  id: '04-mode-hyper-gaming',
  title: '120Hz Hyper Gaming Cockpit',
  category: 'Gaming',
  summary: '120Hz Micro-OLED gaming deck with 3ms X1S latency HUD, Discord, Steam Link & Blood Hunt.',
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
    const frameShell = () => {
      const nav = document.getElementById('site-nav');
      const navH = nav ? nav.getBoundingClientRect().height : 70;
      const top = shell.getBoundingClientRect().top + window.scrollY - navH - 6;
      window.scrollTo({ top: Math.max(0, top), left: 0, behavior: 'auto' });
    };
    frameShell();

    const modeBtn = document.querySelector('#mode-buttons [data-mode="hyper_gaming"]');
    if (!modeBtn) throw new Error('Missing Hyper Gaming mode button');
    modeBtn.click();

    const hz120 = document.querySelector('#hz-buttons [data-hz="120"]');
    if (!hz120) throw new Error('Missing 120 Hz button');
    hz120.click();

    const themeBtn = document.querySelector('#theme-buttons [data-theme="blood_crimson"]');
    if (themeBtn) themeBtn.click();

    const waitFrames = (n) => new Promise((resolve) => {
      let left = n;
      const tick = () => (--left <= 0 ? resolve() : requestAnimationFrame(tick));
      requestAnimationFrame(tick);
    });

    // Wait for the world/UI to flush, then confirm the HUD and rate are live.
    for (let i = 0; i < 12; i += 1) {
      await waitFrames(2);
      const hud = document.getElementById('gaming-hud');
      const hz = document.getElementById('gaming-hz');
      const api = window.__bloodAura;
      const hudOn = Boolean(hud && !hud.hidden);
      const rateOk = hz && /120\\s*Hz/.test(hz.textContent || '');
      const worldOk = !api || (api.world.mode === 'hyper_gaming' && api.world.refreshHz === 120);
      if (hudOn && rateOk && worldOk) break;
      if (i === 11) throw new Error('Gaming HUD failed to light up at 120 Hz');
    }

    if (window.__bloodAura && window.__bloodAura.simStage) {
      const stage = window.__bloodAura.simStage;
      stage.look.yaw = -0.42;
      stage.look.pitch = 0.02;
    }
    // Re-frame the shell after layout settles so the stage + gaming HUD fill the frame.
    frameShell();
    await waitFrames(3);
  `,
  stepScript: `(t, frame, total) => {
    const api = window.__bloodAura;
    const canvas = document.getElementById('sim-canvas');
    if (!canvas) return;
    const state = window.__spec04 || (window.__spec04 = { themed: false });

    const easeInOut = (x) => (x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2);
    const clamp = (n, lo, hi) => Math.min(hi, Math.max(lo, n));

    // Smooth orbit: sweep yaw left -> right with an eased arc and gentle pitch bob.
    const e = easeInOut(clamp(t, 0, 1));
    const yaw = -0.42 + 0.8 * e;
    const pitch = 0.02 + 0.075 * Math.sin(Math.PI * clamp(t, 0, 1)) - 0.03 * e;
    if (api && api.simStage && api.simStage.look) {
      api.simStage.look.yaw = yaw;
      api.simStage.look.pitch = pitch;
    }

    // Feed pointer parallax so the room/lighting drifts with the orbit.
    const rect = canvas.getBoundingClientRect();
    if (rect.width > 0 && rect.height > 0) {
      const nx = Math.sin((t - 0.5) * Math.PI * 1.2) * 0.8;
      const ny = Math.cos(Math.PI * t) * 0.45;
      const x = rect.left + rect.width * (0.5 + nx * 0.42);
      const y = rect.top + rect.height * (0.5 + ny * 0.3);
      const opts = { bubbles: true, cancelable: true, composed: true, pointerId: 7, pointerType: 'mouse', isPrimary: true, clientX: x, clientY: y };
      const prev = state.pointer || { x, y };
      canvas.dispatchEvent(new PointerEvent('pointermove', { ...opts, clientX: prev.x + (x - prev.x) * 0.55, clientY: prev.y + (y - prev.y) * 0.55, buttons: 0 }));
      state.pointer = { x: prev.x + (x - prev.x) * 0.55, y: prev.y + (y - prev.y) * 0.55 };
    }

    // Toggle the theme accent mid-clip: Blood Crimson -> Neon Arcade.
    if (!state.themed && t >= 0.46) {
      state.themed = true;
      const neon = document.querySelector('#theme-buttons [data-theme="neon_arcade"]');
      if (neon) neon.click();
    }

    if (frame === total - 1) {
      // Start the next run clean if the same page is reused.
      state.themed = false;
    }
  }`,
};
