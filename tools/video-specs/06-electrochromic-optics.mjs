// 06 — Additive Optics & 5-Level Electrochromic Dimming
// Captures the #optics-demo hardware bench while stepping the real
// electrochromic dimmer control (#dim-slider in the simulator deck) through
// 0 -> 1 -> 2 -> 3 -> 4 -> 5 -> 2 across the clip.
//
// The #optics-demo bench itself only ships the additive-vs-opaque VR toggle,
// so at capture time we mirror the live dimmer state onto the bench stage as
// an electrochromic lens-tint layer (over the real-world room, under the
// luminous additive windows) plus a compact dimmer HUD.

const DIM_LABELS = [
  'Clear passthrough',
  'Light tint',
  'Balanced tint',
  'Deep focus tint',
  'Near blackout',
  'Full cinema blackout',
];

export default {
  id: '06-electrochromic-optics',
  title: 'Additive Optics & 5-Level Electrochromic Dimming',
  category: 'Hardware',
  summary: 'True #000000 transparent black waveguides with instant 0-to-5 electrochromic lens dimming.',
  path: '/index.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 29,
  setupScript: `
    const bench = document.getElementById('optics-demo');
    if (!bench) throw new Error('#optics-demo not found');

    // Make sure scroll-reveal has fully resolved before framing the shot.
    const section = bench.closest('section') || document;
    for (const node of section.querySelectorAll('[data-reveal]')) node.classList.add('is-visible');
    bench.classList.add('is-visible');

    // Scroll #optics-demo cleanly into the vertical center of the viewport.
    const centerBench = () => {
      const r = bench.getBoundingClientRect();
      const y = window.scrollY + r.top + r.height / 2 - window.innerHeight / 2;
      window.scrollTo({ top: Math.max(0, y), left: 0, behavior: 'instant' });
    };
    centerBench();
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
    centerBench();

    // Inject capture-scoped lens tint + dimmer HUD styles (never persisted).
    if (!document.getElementById('ba-optics-capture-style')) {
      const style = document.createElement('style');
      style.id = 'ba-optics-capture-style';
      style.textContent = [
        '#optics-demo .optics-stage { --ba-dim: 0; }',
        '#optics-demo .optics-window.ow-c { bottom: 22%; }',
        '#optics-demo .optics-hand { bottom: 22%; }',
        '#optics-demo .ba-lens-tint {',
        '  position: absolute; inset: 0; z-index: 1; pointer-events: none;',
        '  background: radial-gradient(125% 95% at 50% 32%, rgba(14, 20, 38, 0.76) 0%, rgba(6, 9, 18, 0.94) 56%, #010206 100%);',
        '  opacity: 0;',
        '  transition: opacity 430ms cubic-bezier(0.22, 1, 0.36, 1);',
        '}',
        '#optics-demo[data-dim-level="1"] .ba-lens-tint { opacity: 0.2; }',
        '#optics-demo[data-dim-level="2"] .ba-lens-tint { opacity: 0.4; }',
        '#optics-demo[data-dim-level="3"] .ba-lens-tint { opacity: 0.58; }',
        '#optics-demo[data-dim-level="4"] .ba-lens-tint { opacity: 0.77; }',
        '#optics-demo[data-dim-level="5"] .ba-lens-tint { opacity: 0.975; }',
        '#optics-demo[data-dim-level="1"] .optics-room { filter: saturate(0.92); }',
        '#optics-demo[data-dim-level="2"] .optics-room { filter: saturate(0.82) brightness(0.95); }',
        '#optics-demo[data-dim-level="3"] .optics-room { filter: saturate(0.7) brightness(0.88); }',
        '#optics-demo[data-dim-level="4"] .optics-room { filter: saturate(0.55) brightness(0.8); }',
        '#optics-demo[data-dim-level="5"] .optics-room { filter: saturate(0.35) brightness(0.62); }',
        '#optics-demo .ba-dim-hud {',
        '  position: absolute; left: 16px; right: 16px; bottom: 12px; z-index: 6;',
        '  padding: 9px 13px 8px; border-radius: 14px;',
        '  border: 1px solid rgba(255, 255, 255, 0.14);',
        '  background: linear-gradient(180deg, rgba(9, 11, 22, 0.82), rgba(5, 6, 13, 0.92));',
        '  box-shadow: 0 14px 34px -16px rgba(0, 0, 0, 0.9), inset 0 1px 0 rgba(255, 255, 255, 0.08);',
        '  -webkit-backdrop-filter: blur(12px) saturate(1.1); backdrop-filter: blur(12px) saturate(1.1);',
        '  color: #f8fafc; pointer-events: none;',
        '}',
        '#optics-demo .ba-dim-hud-top {',
        '  display: flex; align-items: baseline; justify-content: space-between; gap: 10px; margin-bottom: 7px;',
        '}',
        '#optics-demo .ba-dim-title {',
        '  display: inline-flex; align-items: center; gap: 6px;',
        '  font: 700 9px/1 var(--font-mono); letter-spacing: 0.14em; color: #ff8aa3; text-transform: uppercase; white-space: nowrap;',
        '}',
        '#optics-demo .ba-dim-title i {',
        '  width: 6px; height: 6px; border-radius: 50%; background: #ff2e58; box-shadow: 0 0 10px #ff2e58;',
        '}',
        '#optics-demo .ba-dim-readout { display: inline-flex; align-items: baseline; gap: 4px; white-space: nowrap; }',
        '#optics-demo .ba-dim-readout b {',
        '  font: 800 17px/1 var(--font-display); color: #ffffff; font-variant-numeric: tabular-nums;',
        '}',
        '#optics-demo .ba-dim-readout em {',
        '  font: 700 10px/1 var(--font-mono); font-style: normal; color: rgba(255, 255, 255, 0.55);',
        '}',
        '#optics-demo .ba-dim-readout span {',
        '  margin-left: 5px; font: 600 11px/1 var(--font-ui); color: #ffd2dc;',
        '}',
        '#optics-demo .ba-dim-track { position: relative; height: 24px; margin: 0 6px; }',
        '#optics-demo .ba-dim-rail {',
        '  position: absolute; left: 0; right: 0; top: 5px; height: 4px; border-radius: 999px; background: rgba(255, 255, 255, 0.15); overflow: hidden;',
        '}',
        '#optics-demo .ba-dim-fill {',
        '  display: block; height: 100%; width: 0%; border-radius: inherit;',
        '  background: linear-gradient(90deg, #38bdf8 0%, #a78bfa 48%, #ff2e58 100%);',
        '  box-shadow: 0 0 12px rgba(255, 46, 88, 0.7);',
        '  transition: width 430ms cubic-bezier(0.22, 1, 0.36, 1);',
        '}',
        '#optics-demo .ba-dim-stop {',
        '  position: absolute; top: 0; width: 14px; height: 14px; margin-left: -7px; border-radius: 50%;',
        '  display: flex; align-items: center; justify-content: center;',
        '  border: 1.5px solid rgba(255, 255, 255, 0.3); background: #0a0c16;',
        '  font: 700 7px/1 var(--font-mono); color: rgba(255, 255, 255, 0.5);',
        '  transition: background 260ms ease, border-color 260ms ease, box-shadow 260ms ease, color 260ms ease, transform 260ms ease;',
        '}',
        '#optics-demo .ba-dim-stop.is-active { border-color: rgba(255, 138, 163, 0.9); color: #ffffff; background: #3a1220; }',
        '#optics-demo .ba-dim-stop.is-current { background: #ff2e58; border-color: #fff; box-shadow: 0 0 14px rgba(255, 46, 88, 0.95); transform: scale(1.18); color: #fff; }',
      ].join('\\n');
      document.head.appendChild(style);
    }

    // Add the lens-tint layer (above the real room, below the additive windows)
    // and the dimmer HUD to the optics stage.
    const stage = bench.querySelector('.optics-stage');
    if (stage && !stage.querySelector('.ba-lens-tint')) {
      const tint = document.createElement('div');
      tint.className = 'ba-lens-tint';
      tint.setAttribute('aria-hidden', 'true');
      stage.appendChild(tint);
    }
    if (stage && !stage.querySelector('.ba-dim-hud')) {
      const hud = document.createElement('div');
      hud.className = 'ba-dim-hud';
      hud.setAttribute('aria-hidden', 'true');
      let stops = '';
      for (let i = 0; i <= 5; i += 1) {
        stops += '<span class="ba-dim-stop' + (i === 0 ? ' is-active is-current' : '') + '" data-stop="' + i + '" style="left: ' + (i / 5) * 100 + '%">' + i + '</span>';
      }
      hud.innerHTML =
        '<div class="ba-dim-hud-top">' +
          '<span class="ba-dim-title"><i></i>Electrochromic lens</span>' +
          '<span class="ba-dim-readout"><b class="ba-dim-level">0</b><em>/5</em><span class="ba-dim-label">Clear passthrough</span></span>' +
        '</div>' +
        '<div class="ba-dim-track">' +
          '<span class="ba-dim-rail"><i class="ba-dim-fill"></i></span>' +
          stops +
        '</div>';
      stage.appendChild(hud);
    }

    bench.dataset.dimLevel = '0';
    window.__baOpticsDim = -1;
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
    centerBench();
  `,
  stepScript: `(t, frame, total) => {
    // 0 -> 1 -> 2 -> 3 -> 4 -> 5 -> 2 across the 3.5s clip.
    const thresholds = [0.1, 0.22, 0.34, 0.46, 0.58, 0.76];
    const levels = [0, 1, 2, 3, 4, 5, 2];
    let level = levels[0];
    for (let i = 0; i < thresholds.length; i += 1) {
      if (t >= thresholds[i]) level = levels[i + 1];
    }
    if (window.__baOpticsDim === level) return;
    window.__baOpticsDim = level;

    const bench = document.getElementById('optics-demo');
    if (!bench) return;

    // Drive the real electrochromic dimming control in the live simulator.
    const slider = document.getElementById('dim-slider');
    if (slider) {
      slider.value = String(level);
      slider.dispatchEvent(new Event('input', { bubbles: true }));
    }

    // Mirror the same level onto the optics bench stage.
    bench.dataset.dimLevel = String(level);
    const labels = ${JSON.stringify(DIM_LABELS)};
    const hud = bench.querySelector('.ba-dim-hud');
    if (!hud) return;
    const levelEl = hud.querySelector('.ba-dim-level');
    const labelEl = hud.querySelector('.ba-dim-label');
    const fillEl = hud.querySelector('.ba-dim-fill');
    if (levelEl) levelEl.textContent = String(level);
    if (labelEl) labelEl.textContent = labels[level] || '';
    if (fillEl) fillEl.style.width = ((level / 5) * 100) + '%';
    for (const stop of hud.querySelectorAll('.ba-dim-stop')) {
      const n = Number(stop.dataset.stop);
      stop.classList.toggle('is-active', n <= level);
      stop.classList.toggle('is-current', n === level);
    }
  }`,
};
