// 05 — Zen Ambient Minimalist Mode: Blood Aura Stage
// Opens the live playground centered on the calm Zen Ambient passthrough mode,
// sweeps the spatial camera gently, cycles Prism Cyan -> Zen theme and back,
// and previews the palm-up radial dock before closing it cleanly.

export default {
  id: '05-mode-zen-ambient',
  title: 'Zen Ambient Minimalist Mode',
  category: 'Spatial OS',
  summary: 'Distraction-free calm passthrough canvas with whisper-quiet ambient framing and radial dock.',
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
    const stage = document.getElementById('sim-stage');
    if (!shell) throw new Error('Missing #sim-shell');

    // Center the live spatial shell, then keep the whole stage inside the viewport.
    shell.scrollIntoView({ behavior: 'auto', block: 'center', inline: 'center' });
    if (stage) {
      const r = stage.getBoundingClientRect();
      const targetTop = Math.max(10, (window.innerHeight - r.height) / 2);
      window.scrollBy(0, r.top - targetTop);
    }

    // Locate the Zen Ambient mode button in #mode-buttons (falls back gracefully
    // to the calm passthrough / focus presets if labelled differently).
    const modeButtons = Array.from(document.querySelectorAll('#mode-buttons [data-mode]'));
    const isZen = (btn) => /zen/i.test(
      [btn.dataset.mode || '', btn.textContent || '', btn.getAttribute('aria-label') || '', btn.title || ''].join(' ')
    );
    const modeBtn =
      modeButtons.find(isZen) ||
      modeButtons.find((b) => b.dataset.mode === 'zen_ambient') ||
      modeButtons.find((b) => b.dataset.mode === 'spatial_party') ||
      modeButtons.find((b) => b.dataset.mode === 'focus_pod') ||
      modeButtons[modeButtons.length - 1];
    if (!modeBtn) throw new Error('Missing Zen Ambient mode button in #mode-buttons');
    modeBtn.click();

    // Theme helper shared with the step script.
    window.__zenFindTheme = (pattern) => {
      const buttons = Array.from(document.querySelectorAll('#theme-buttons [data-theme]'));
      const match = buttons.find((btn) => pattern.test(
        [btn.dataset.theme || '', btn.textContent || '', btn.getAttribute('aria-label') || '', btn.title || ''].join(' ')
      ));
      return match || null;
    };
    window.__zenThemeButton = () => {
      const buttons = Array.from(document.querySelectorAll('#theme-buttons [data-theme]'));
      return buttons.find((btn) => /zen/i.test(
        [btn.dataset.theme || '', btn.getAttribute('aria-label') || '', btn.title || ''].join(' ')
      )) ||
        buttons.find((btn) => btn.dataset.theme === 'pure_minimal') ||
        buttons.find((btn) => btn.dataset.theme === 'obsidian_gold') ||
        buttons.find((btn) => btn.dataset.theme === 'neon_arcade') ||
        null;
    };

    const prism = window.__zenFindTheme(/prism\\s*cyan|prism_cyan/i);
    if (prism) prism.click();

    const waitFrames = (n) => new Promise((resolve) => {
      let left = n;
      const tick = () => (--left <= 0 ? resolve() : requestAnimationFrame(tick));
      requestAnimationFrame(tick);
    });

    // Let the mode switch, theme transition and layout reveal settle.
    for (let i = 0; i < 10; i += 1) await waitFrames(2);

    const api = window.__bloodAura;
    if (api && api.simStage) {
      api.simStage.recenterCamera();
      api.simStage.look.yaw = -0.22;
      api.simStage.look.pitch = 0.01;
      if (typeof api.ui?.closeRadial === 'function') api.ui.closeRadial();
    }

    // Re-center the stage after the layout settles.
    if (stage) {
      const r = stage.getBoundingClientRect();
      const targetTop = Math.max(10, (window.innerHeight - r.height) / 2);
      window.scrollBy(0, r.top - targetTop);
    }
    await waitFrames(3);
  `,
  stepScript: `(t, frame, total) => {
    const api = window.__bloodAura;
    const canvas = document.getElementById('sim-canvas');
    const state = window.__spec05 || (window.__spec05 = { zenApplied: false, prismRestored: false, radialOpen: false });
    const clamp = (n, lo, hi) => Math.min(hi, Math.max(lo, n));
    const easeInOut = (x) => (x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2);
    const tt = clamp(t, 0, 1);

    // Gentle camera orbit sweep across the calm passthrough canvas.
    const e = easeInOut(tt);
    const yaw = -0.22 + 0.52 * e + 0.035 * Math.sin(tt * Math.PI * 2);
    const pitch = 0.01 + 0.05 * Math.sin(tt * Math.PI) - 0.015 * e;
    if (api && api.simStage && api.simStage.look) {
      api.simStage.look.yaw = yaw;
      api.simStage.look.pitch = pitch;
    }

    // Feed subtle pointer parallax so the room drifts softly with the orbit.
    if (canvas) {
      const rect = canvas.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0) {
        const nx = Math.sin((tt - 0.5) * Math.PI * 1.4) * 0.62;
        const ny = Math.cos(Math.PI * tt) * 0.34;
        const x = rect.left + rect.width * (0.5 + nx * 0.4);
        const y = rect.top + rect.height * (0.5 + ny * 0.28);
        const prev = state.pointer || { x, y };
        const sx = prev.x + (x - prev.x) * 0.5;
        const sy = prev.y + (y - prev.y) * 0.5;
        const opts = {
          bubbles: true, cancelable: true, composed: true,
          pointerId: 5, pointerType: 'mouse', isPrimary: true,
          clientX: sx, clientY: sy, buttons: 0,
        };
        canvas.dispatchEvent(new PointerEvent('pointermove', opts));
        state.pointer = { x: sx, y: sy };
      }
    }

    // Theme cycle: Prism Cyan at open -> Zen theme mid-clip -> back to Prism Cyan.
    const clickTheme = (btn) => {
      if (btn && typeof btn.click === 'function') btn.click();
    };
    const prismBtn = () => window.__zenFindTheme ? window.__zenFindTheme(/prism\\s*cyan|prism_cyan/i) : document.querySelector('#theme-buttons [data-theme="prism_cyan"]');
    const zenBtn = () => (window.__zenThemeButton ? window.__zenThemeButton() : document.querySelector('#theme-buttons [data-theme="pure_minimal"]'));

    if (frame === 0) {
      state.zenApplied = false;
      state.prismRestored = false;
      state.radialOpen = false;
      state.pointer = null;
      clickTheme(prismBtn());
    }
    if (!state.zenApplied && frame >= 11) {
      state.zenApplied = true;
      clickTheme(zenBtn());
    }
    if (!state.prismRestored && frame >= 31) {
      state.prismRestored = true;
      clickTheme(prismBtn());
    }

    // Radial dock preview: bloom open calmly, hold, then close cleanly.
    const radialToggle = document.querySelector('#gesture-bar [data-gesture="radial"]');
    if (frame === 17 && !state.radialOpen) {
      state.radialOpen = true;
      if (radialToggle && typeof radialToggle.click === 'function') radialToggle.click();
      else if (typeof api?.ui?.openRadial === 'function') api.ui.openRadial();
    }
    if (frame === 33 && state.radialOpen) {
      state.radialOpen = false;
      if (radialToggle && typeof radialToggle.click === 'function') radialToggle.click();
      else if (typeof api?.ui?.closeRadial === 'function') api.ui.closeRadial();
    }

    // Ensure the radial dock ends fully hidden on the last frame.
    if (frame === total - 1) {
      if (radialToggle && radialToggle.getAttribute('aria-pressed') === 'true') radialToggle.click();
      else if (typeof api?.ui?.closeRadial === 'function') api.ui.closeRadial();
    }
  }`,
};
