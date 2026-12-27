// Blood Aura — Video Capture Spec 37: Additive Micro-OLED Accessibility & CVD Daltonization
//
// Mounts the interactive Optics Accessibility Lab (`js/optics-accessibility-lab.js`)
// into the 1280x720 studio stage and drives its real controls for 3.5 s @ 12 fps:
//   • CVD Machado 2009 cycle: Deuteranopia → Protanopia → Tritanopia
//   • Daltonization correction toggled OFF → ON → OFF → ON
//   • Ambient lux swept 200 → 15,000 → 4,000 → 450 lx while the electrochromic
//     dimmer sweeps 0 → 5 → 2 → 5 → 2, tracing WCAG AA → FAIL → AA → AAA → AA_LARGE → AAA
//   • 32-PPD legibility swept from TOO SMALL → COMFORTABLE → CRISP (+ AAA)
//
// A capture-scoped HUD rail, sun-glow layer, swatch legend and timeline are
// injected into the lab root only for the video (nothing is persisted).

export default {
  id: '37-optics-cvd-accessibility',
  title: 'Additive Micro-OLED Accessibility & CVD Daltonization',
  category: 'Hardware',
  summary: 'Machado colorblindness simulation, WCAG AAA contrast under sunlight, and 32-PPD legibility lab.',
  path: '/__studio.html?title=Optics+Accessibility+Lab',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 800,
  posterFrameIndex: 20,
  mountLab: {
    modulePath: './js/optics-accessibility-lab.js',
    exportName: 'mountOpticsAccessibilityLab',
    options: {},
  },
  setupScript: `
    const host = document.getElementById('studio-stage');
    if (!host) throw new Error('Missing #studio-stage');
    const root = host.querySelector('[data-optics-root]');
    if (!root) throw new Error('Optics accessibility lab did not mount');

    // ── Capture-scoped cinema stylesheet (fits 1280x720 with no scroll) ──
    if (!document.getElementById('oal37-clip-style')) {
      const style = document.createElement('style');
      style.id = 'oal37-clip-style';
      style.textContent = [
        'html, body { margin: 0 !important; padding: 0 !important; height: 100% !important; overflow: hidden !important; background: #03050b !important; }',
        '#studio-stage { width: 1280px !important; height: 720px !important; margin: 0 !important; padding: 0 !important; overflow: hidden !important; }',
        '.oal { position: relative !important; width: 1280px !important; height: 720px !important; border-radius: 0 !important; border: 0 !important; padding: 12px 20px 10px !important; gap: 9px !important; display: grid !important; grid-template-rows: auto auto minmax(0, 1fr) auto !important; overflow: hidden !important; background: radial-gradient(circle at 10% -12%, rgba(255, 92, 122, 0.16), transparent 46%), radial-gradient(circle at 52% 118%, rgba(63, 200, 255, 0.10), transparent 56%), #04060c !important; font-family: Inter, ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif !important; }',
        '.oal > .oal37-ambient { position: absolute !important; inset: 0 !important; pointer-events: none !important; z-index: 0 !important; background: radial-gradient(circle at 86% -8%, rgba(255, 194, 96, 0.55) 0%, rgba(255, 142, 70, 0.24) 32%, rgba(255, 142, 70, 0) 64%) !important; opacity: 0; }',
        '.oal > *:not(.oal37-ambient) { position: relative !important; z-index: 1 !important; }',

        /* Header + live HUD rail */
        '.oal-header { align-items: center !important; flex-wrap: nowrap !important; gap: 12px !important; }',
        '.oal-header > div:first-child { min-width: 0; flex: 1 1 auto; }',
        '.oal-title { font-size: 22px !important; line-height: 1.12 !important; letter-spacing: 0.004em !important; margin: 0 0 3px !important; color: #f5f9ff !important; }',
        '.oal-sub { font-size: 11px !important; line-height: 1.3 !important; margin: 0 !important; letter-spacing: 0.01em !important; color: #8fa5c2 !important; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }',
        '.oal-header > .oal-badge { flex: none; font-size: 12.5px !important; padding: 7px 12px !important; border-width: 1.5px !important; border-radius: 10px !important; white-space: nowrap; letter-spacing: 0.09em !important; background: rgba(6, 10, 18, 0.82) !important; min-width: 88px; justify-content: center; }',
        '.oal37-rail { flex: none; display: flex; gap: 6px; align-items: stretch; }',
        '.oal37-tile { min-width: 92px; padding: 6px 9px 7px; border-radius: 10px; border: 1px solid rgba(130, 200, 255, 0.18); background: linear-gradient(180deg, rgba(11, 16, 28, 0.94), rgba(6, 9, 17, 0.96)); display: flex; flex-direction: column; justify-content: space-between; gap: 4px; box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05); }',
        '.oal37-tile small { font-size: 7.5px; line-height: 1; letter-spacing: 0.16em; text-transform: uppercase; color: #8296b2; font-weight: 700; white-space: nowrap; }',
        '.oal37-tile b { font-size: 13px; line-height: 1.1; font-weight: 800; color: #f8fbff; font-variant-numeric: tabular-nums; white-space: nowrap; letter-spacing: 0.01em; }',
        '.oal37-tile[data-tile="mode"] { min-width: 120px; border-color: rgba(255, 92, 122, 0.34); }',
        '.oal37-tile[data-tile="mode"] b { color: #ff8aa3; }',
        '.oal37-tile[data-tile="mode"][data-mode="PROTANOPIA"] { border-color: rgba(255, 184, 92, 0.4); }',
        '.oal37-tile[data-tile="mode"][data-mode="PROTANOPIA"] b { color: #ffbe6b; }',
        '.oal37-tile[data-tile="mode"][data-mode="TRITANOPIA"] { border-color: rgba(63, 200, 255, 0.42); }',
        '.oal37-tile[data-tile="mode"][data-mode="TRITANOPIA"] b { color: #6fd6ff; }',
        '.oal37-tile[data-tile="dalt"] { min-width: 86px; }',
        '.oal37-tile[data-tile="dalt"] b { color: #7f93ae; }',
        '.oal37-tile[data-tile="dalt"][data-on="true"] { border-color: rgba(107, 255, 176, 0.5); background: linear-gradient(180deg, rgba(10, 32, 24, 0.95), rgba(6, 16, 12, 0.96)); }',
        '.oal37-tile[data-tile="dalt"][data-on="true"] b { color: #6bffb0; text-shadow: 0 0 12px rgba(107, 255, 176, 0.55); }',
        '.oal37-tile[data-tile="lux"] { min-width: 106px; }',
        '.oal37-bar { height: 4px; border-radius: 999px; background: rgba(255, 255, 255, 0.12); overflow: hidden; display: block; }',
        '.oal37-bar i { display: block; height: 100%; width: 0%; border-radius: inherit; background: linear-gradient(90deg, #3fc8ff, #ffd166, #ff8a3c); }',
        '.oal37-dots { display: flex; gap: 3px; align-items: center; height: 4px; }',
        '.oal37-dots i { flex: 1 1 0; height: 4px; border-radius: 999px; background: rgba(255, 255, 255, 0.14); }',
        '.oal37-dots i.is-on { background: #ff5c7a; box-shadow: 0 0 8px rgba(255, 92, 122, 0.8); }',
        '.oal37-tile[data-tile="ppd"] { min-width: 104px; }',
        '.oal37-tile[data-tile="ppd"] b { color: #c9e9ff; }',

        /* Control panels */
        '.oal-grid { grid-template-columns: 1.05fr 1fr 1fr !important; gap: 10px !important; }',
        '.oal-panel { padding: 10px 12px 11px !important; border-radius: 12px !important; gap: 6px !important; background: linear-gradient(180deg, rgba(13, 18, 31, 0.9), rgba(7, 10, 19, 0.92)) !important; border: 1px solid rgba(120, 200, 255, 0.16) !important; }',
        '.oal-panel h3 { font-size: 9.5px !important; letter-spacing: 0.16em !important; color: #6fd2ff !important; margin: 0 !important; }',
        '.oal-control { gap: 2px !important; font-size: 10.5px !important; line-height: 1.2 !important; color: #93a7c2 !important; }',
        '.oal-control select { height: 28px !important; padding: 3px 8px !important; font-size: 11.5px !important; border-radius: 8px !important; }',
        '.oal-control input[type="range"] { height: 16px !important; margin: 0 !important; }',
        '.oal-row { font-size: 10.5px !important; }',
        '.oal-toggle { font-size: 11px !important; gap: 6px !important; color: #eaf2ff !important; }',
        '.oal-toggle input { width: 14px !important; height: 14px !important; margin: 0 !important; accent-color: #6bffb0 !important; }',
        '.oal-readout { font-size: 11px !important; }',
        '.oal-legibility-bar { height: 7px !important; }',
        '.oal-legibility-fill { transition: width 90ms linear !important; }',
        '[data-optics-legibility-readout] { font-size: 10.5px !important; line-height: 1.35 !important; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; min-height: 28px; }',

        /* Comparison cards + swatches */
        '.oal37-compare { display: flex !important; flex-direction: column !important; gap: 8px !important; padding: 11px 12px 11px !important; min-height: 0 !important; }',
        '.oal-cards { display: grid !important; grid-template-columns: repeat(3, minmax(0, 1fr)) !important; gap: 10px !important; flex: 1 1 0 !important; min-height: 134px !important; }',
        '.oal-card { height: 100%; min-height: 0 !important; padding: 12px 15px 13px !important; border-radius: 13px !important; border: 1px solid rgba(255, 255, 255, 0.16) !important; background: #000 !important; display: flex !important; flex-direction: column !important; gap: 7px !important; position: relative; overflow: hidden; box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.06), 0 10px 26px -18px #000; }',
        '.oal-card::after { content: ""; position: absolute; inset: 0; background: linear-gradient(180deg, rgba(255, 255, 255, 0.045), transparent 36%); pointer-events: none; }',
        '.oal-card-title { font-size: 10px !important; letter-spacing: 0.15em !important; color: #93a7c2 !important; font-weight: 700; display: flex; align-items: center; gap: 6px; }',
        '.oal-card-title::before { content: ""; width: 6px; height: 6px; border-radius: 50%; background: #9fb2cc; }',
        '.oal-card-title::after { margin-left: auto; font-size: 8px; letter-spacing: 0.12em; color: #5c6f88; font-weight: 700; }',
        '.oal-card:nth-child(1) .oal-card-title::after { content: "SRGB"; }',
        '.oal-card:nth-child(2) .oal-card-title::after { content: "MACHADO 2009"; }',
        '.oal-card:nth-child(3) .oal-card-title::after { content: "DALTON SHIFT"; }',
        '.oal-card:nth-child(2) .oal-card-title::before { background: #ffb85c; box-shadow: 0 0 8px rgba(255, 184, 92, 0.7); }',
        '.oal-card:nth-child(3) .oal-card-title::before { background: #6bffb0; box-shadow: 0 0 8px rgba(107, 255, 176, 0.7); }',
        '.oal-card > div:nth-child(2) { font-size: 23px !important; line-height: 1.08 !important; letter-spacing: -0.015em !important; margin-top: 2px !important; }',
        '.oal-card > div:nth-child(3) { font-size: 13px !important; line-height: 1.25 !important; opacity: 0.95; }',
        '.oal-card > div:nth-child(4) { font-size: 12px !important; line-height: 1.3 !important; margin-top: auto !important; padding: 7px 9px !important; border-radius: 7px; background: rgba(255, 255, 255, 0.05); }',
        '.oal37-legend { display: grid; grid-template-columns: 76px repeat(3, minmax(0, 1fr)); gap: 8px; margin-top: 2px; font-size: 8.5px; line-height: 1.1; letter-spacing: 0.13em; text-transform: uppercase; color: #8296b2; font-weight: 700; }',
        '.oal37-legend span:first-child { padding-left: 2px; }',
        '[data-optics-swatches] { display: flex; flex-direction: column; gap: 4px; }',
        '.oal-swatch-row { grid-template-columns: 76px repeat(3, minmax(0, 1fr)) !important; gap: 8px !important; height: 26px; font-size: 10px !important; color: #93a7c2 !important; }',
        '.oal-swatch-row > span:first-child { font-size: 10px; letter-spacing: 0.06em; text-transform: uppercase; font-weight: 600; padding-left: 2px; }',
        '.oal-chip { height: 26px !important; border-radius: 7px !important; font-size: 10.5px !important; letter-spacing: 0.03em; box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.28); }',

        /* Timeline */
        '.oal37-timeline { display: flex; flex-direction: column; gap: 5px; padding-top: 1px; }',
        '.oal37-segs { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; font-size: 8.5px; line-height: 1.15; letter-spacing: 0.14em; font-weight: 700; color: #5c6f88; text-transform: uppercase; }',
        '.oal37-segs span { padding-left: 5px; border-left: 2px solid rgba(130, 160, 200, 0.22); }',
        '.oal37-segs span.is-active { color: #f4f9ff; border-left-color: #ff5c7a; }',
        '.oal37-segs span[data-oal37-seg="PROTANOPIA"].is-active { border-left-color: #ffb85c; }',
        '.oal37-segs span[data-oal37-seg="TRITANOPIA"].is-active { border-left-color: #3fc8ff; }',
        '.oal37-track { position: relative; height: 6px; border-radius: 999px; background: rgba(255, 255, 255, 0.12); }',
        '.oal37-track > i.oal37-fill { position: absolute; left: 0; top: 0; bottom: 0; width: 0%; border-radius: inherit; background: linear-gradient(90deg, #ff3f62, #ffb85c 50%, #3fc8ff); }',
        '.oal37-mark { position: absolute; top: 50%; width: 8px; height: 8px; margin: -4px 0 0 -4px; border-radius: 2px; transform: rotate(45deg); background: #0b1220; border: 1.5px solid #7f93ae; }',
        '.oal37-mark.is-hit { background: #6bffb0; border-color: #d9ffe9; box-shadow: 0 0 10px rgba(107, 255, 176, 0.8); }',
        '.oal37-head { position: absolute; top: 50%; width: 12px; height: 12px; margin: -6px 0 0 -6px; border-radius: 50%; background: #fff; box-shadow: 0 0 0 3px rgba(255, 255, 255, 0.18), 0 0 16px rgba(255, 255, 255, 0.8); }',
      ].join('\\n');
      document.head.appendChild(style);
    }

    // ── Sun-glow ambient layer behind the UI ─────────────────────────────
    const ambientLayer = document.createElement('div');
    ambientLayer.className = 'oal37-ambient';
    ambientLayer.setAttribute('aria-hidden', 'true');
    root.insertBefore(ambientLayer, root.firstChild);

    // ── Live HUD rail in the header ──────────────────────────────────────
    const header = root.querySelector('.oal-header');
    const badge = root.querySelector('[data-optics-contrast-badge]');
    const rail = document.createElement('div');
    rail.className = 'oal37-rail';
    rail.setAttribute('aria-hidden', 'true');
    rail.innerHTML = [
      '<div class="oal37-tile" data-tile="mode" data-mode="DEUTERANOPIA">',
        '<small data-oal37="mode-label">CVD MODE · M-cone</small>',
        '<b data-oal37="mode">DEUTERANOPIA</b>',
      '</div>',
      '<div class="oal37-tile" data-tile="dalt" data-on="false">',
        '<small>Daltonize</small>',
        '<b data-oal37="dalt">OFF</b>',
      '</div>',
      '<div class="oal37-tile" data-tile="lux">',
        '<small>Ambient Lux</small>',
        '<b data-oal37="lux">200 lx</b>',
        '<span class="oal37-bar"><i data-oal37="lux-bar"></i></span>',
      '</div>',
      '<div class="oal37-tile" data-tile="dim">',
        '<small>Electrochromic</small>',
        '<b data-oal37="dim">0/5</b>',
        '<span class="oal37-dots" data-oal37="dim-dots"><i></i><i></i><i></i><i></i><i></i></span>',
      '</div>',
      '<div class="oal37-tile" data-tile="ppd">',
        '<small>32-PPD Text</small>',
        '<b data-oal37="ppd">3.8 px</b>',
      '</div>',
    ].join('');
    if (header) header.insertBefore(rail, badge || null);

    // ── Swatch legend + comparison section hook ─────────────────────────
    const swatches = root.querySelector('[data-optics-swatches]');
    if (swatches && swatches.parentNode) {
      const legend = document.createElement('div');
      legend.className = 'oal37-legend';
      legend.innerHTML = '<span>Palette</span><span>Raw sRGB</span><span data-oal37="sim-label">Deuteranopia Sim</span><span>Daltonized</span>';
      swatches.parentNode.insertBefore(legend, swatches);
    }
    const cards = root.querySelector('[data-optics-cards]');
    const compare = cards && cards.closest ? cards.closest('.oal-panel') : null;
    if (compare) compare.classList.add('oal37-compare');

    // ── Bottom timeline (mode segments + Daltonize toggle markers) ──────
    const timeline = document.createElement('div');
    timeline.className = 'oal37-timeline';
    timeline.setAttribute('aria-hidden', 'true');
    timeline.innerHTML = [
      '<div class="oal37-segs">',
        '<span data-oal37-seg="DEUTERANOPIA">Deuteranopia · M-cone</span>',
        '<span data-oal37-seg="PROTANOPIA">Protanopia · L-cone</span>',
        '<span data-oal37-seg="TRITANOPIA">Tritanopia · S-cone</span>',
      '</div>',
      '<div class="oal37-track">',
        '<i class="oal37-fill" data-oal37="fill"></i>',
        '<span class="oal37-mark" data-oal37-mark="10" style="left:24.4%"></span>',
        '<span class="oal37-mark" data-oal37-mark="24" style="left:58.5%"></span>',
        '<span class="oal37-mark" data-oal37-mark="32" style="left:78.0%"></span>',
        '<span class="oal37-head" data-oal37="head" style="left:0%"></span>',
      '</div>',
    ].join('');
    root.appendChild(timeline);

    const find = (selector) => root.querySelector(selector);
    const modeTile = find('[data-tile="mode"]');
    window.__oal37Els = {
      root: root,
      ambient: ambientLayer,
      modeTile: modeTile,
      mode: find('[data-oal37="mode"]'),
      modeLabel: find('[data-oal37="mode-label"]'),
      daltTile: find('[data-tile="dalt"]'),
      dalt: find('[data-oal37="dalt"]'),
      lux: find('[data-oal37="lux"]'),
      luxBar: find('[data-oal37="lux-bar"]'),
      dim: find('[data-oal37="dim"]'),
      dimDots: Array.prototype.slice.call(root.querySelectorAll('[data-oal37="dim-dots"] i')),
      ppd: find('[data-oal37="ppd"]'),
      simLabel: find('[data-oal37="sim-label"]'),
      fill: find('[data-oal37="fill"]'),
      head: find('[data-oal37="head"]'),
      segs: Array.prototype.slice.call(root.querySelectorAll('[data-oal37-seg]')),
      marks: Array.prototype.slice.call(root.querySelectorAll('[data-oal37-mark]')),
      badge: badge,
    };

    if (typeof window.__studioController.render === 'function') window.__studioController.render();
    window.scrollTo(0, 0);
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
  `,
  stepScript: `(t, frame, total) => {
    const els = window.__oal37Els;
    const host = document.getElementById('studio-stage');
    const ctrl = window.__studioController;
    if (!els || !host || !ctrl) return;

    const cvd = host.querySelector('[data-optics-cvd]');
    const dalt = host.querySelector('[data-optics-daltonize]');
    const ambient = host.querySelector('[data-optics-ambient]');
    const dimming = host.querySelector('[data-optics-dimming]');
    const font = host.querySelector('[data-optics-font]');
    const distance = host.querySelector('[data-optics-distance]');
    if (!cvd || !dalt || !ambient || !dimming || !font || !distance) return;

    const clamp01 = (v) => (v < 0 ? 0 : v > 1 ? 1 : v);
    const ease = (v) => { const x = clamp01(v); return x * x * (3 - 2 * x); };
    const span = (f, a, b) => clamp01((f - a) / Math.max(1, b - a));
    const lerp = (a, b, k) => a + (b - a) * k;

    const f = frame;
    const last = Math.max(1, total - 1);

    // 1) CVD mode cycle — Deuteranopia → Protanopia → Tritanopia (14 frames each).
    const mode = f < 14 ? 'DEUTERANOPIA' : f < 28 ? 'PROTANOPIA' : 'TRITANOPIA';

    // 2) Daltonization toggle — OFF → ON (f10) → OFF (f24) → ON (f32).
    const daltonizeOn = (f >= 10 && f < 24) || f >= 32;

    // 3) Ambient lux sweep — 200 → 15,000 lx (f0-6), hold, → 4,000 lx (f14-20),
    //    hold, → 450 lx (f35-41).
    let lux;
    if (f <= 6) lux = lerp(200, 15000, ease(span(f, 0, 6)));
    else if (f <= 13) lux = 15000;
    else if (f <= 20) lux = lerp(15000, 4000, ease(span(f, 14, 20)));
    else if (f <= 34) lux = 4000;
    else lux = lerp(4000, 450, ease(span(f, 35, last)));
    const luxValue = Math.round(lux / 10) * 10;

    // 4) Electrochromic dimmer sweep — 0 (f0-6) → 5 (f7-13), hold, → 2 (f21-27),
    //    → 5 (f28-34), → 2 (f35-41).
    let dimLevel;
    if (f <= 6) dimLevel = 0;
    else if (f <= 13) dimLevel = Math.round(lerp(0, 5, span(f, 6, 13)));
    else if (f <= 20) dimLevel = 5;
    else if (f <= 27) dimLevel = Math.round(lerp(5, 2, span(f, 20, 27)));
    else if (f <= 34) dimLevel = Math.round(lerp(2, 5, span(f, 27, 34)));
    else dimLevel = Math.round(lerp(5, 2, span(f, 34, last)));

    // 5) 32-PPD legibility sweep — 14 sp @ 2.4 m → 28 sp @ 1.2 m → 22 sp @ 1.4 m.
    const fontSp = Math.round(
      f <= 24
        ? lerp(14, 28, ease(f / 24))
        : lerp(28, 22, ease((f - 24) / Math.max(1, last - 24))),
    );
    const distM = Math.round(
      (f <= 24
        ? lerp(2.4, 1.2, ease(f / 24))
        : lerp(1.2, 1.4, ease((f - 24) / Math.max(1, last - 24)))) * 10,
    ) / 10;

    // Drive the lab's real native controls (exactly what a user would touch).
    if (cvd.value !== mode) {
      cvd.value = mode;
      cvd.dispatchEvent(new Event('change', { bubbles: true }));
    }
    if (dalt.checked !== daltonizeOn) {
      dalt.checked = daltonizeOn;
      dalt.dispatchEvent(new Event('change', { bubbles: true }));
    }
    const luxStr = String(luxValue);
    if (ambient.value !== luxStr) {
      ambient.value = luxStr;
      ambient.dispatchEvent(new Event('input', { bubbles: true }));
    }
    const dimStr = String(dimLevel);
    if (dimming.value !== dimStr) {
      dimming.value = dimStr;
      dimming.dispatchEvent(new Event('input', { bubbles: true }));
    }
    const fontStr = String(fontSp);
    if (font.value !== fontStr) {
      font.value = fontStr;
      font.dispatchEvent(new Event('input', { bubbles: true }));
    }
    const distStr = distM.toFixed(1);
    if (distance.value !== distStr) {
      distance.value = distStr;
      distance.dispatchEvent(new Event('input', { bubbles: true }));
    }

    // Pull the freshly computed engine snapshot for the HUD + timeline.
    const snap = typeof ctrl.getSnapshot === 'function' ? ctrl.getSnapshot() : null;
    if (!snap) return;

    const coneNames = { DEUTERANOPIA: 'M-cone', PROTANOPIA: 'L-cone', TRITANOPIA: 'S-cone' };
    const shortNames = { DEUTERANOPIA: 'Deuteranopia', PROTANOPIA: 'Protanopia', TRITANOPIA: 'Tritanopia' };

    if (els.modeTile) els.modeTile.dataset.mode = snap.cvdMode;
    if (els.mode) els.mode.textContent = snap.cvdMode;
    if (els.modeLabel) els.modeLabel.textContent = 'CVD MODE · ' + (coneNames[snap.cvdMode] || '');
    if (els.daltTile) els.daltTile.dataset.on = snap.daltonize ? 'true' : 'false';
    if (els.dalt) els.dalt.textContent = snap.daltonize ? 'ON' : 'OFF';

    if (els.lux) els.lux.textContent = snap.ambientLux.toLocaleString('en-US') + ' lx';
    const luxNorm = clamp01(
      (Math.log10(Math.max(10, snap.ambientLux)) - 1) / (Math.log10(40000) - 1),
    );
    if (els.luxBar) els.luxBar.style.width = (luxNorm * 100).toFixed(1) + '%';
    if (els.dim) els.dim.textContent = snap.dimming + '/5';
    for (let i = 0; i < els.dimDots.length; i += 1) {
      els.dimDots[i].classList.toggle('is-on', i < snap.dimming);
    }
    if (els.ppd) els.ppd.textContent = snap.legibility.renderedPx.toFixed(1) + ' px';
    if (els.badge) els.badge.textContent = 'WCAG ' + String(snap.contrast.wcag).replace('_', ' ');
    if (els.simLabel) els.simLabel.textContent = (shortNames[snap.cvdMode] || 'CVD') + ' Sim';

    // Timeline playhead + Daltonize toggle markers.
    const progress = clamp01(f / last);
    const pct = (progress * 100).toFixed(2) + '%';
    if (els.fill) els.fill.style.width = pct;
    if (els.head) els.head.style.left = pct;
    for (const seg of els.segs) {
      seg.classList.toggle('is-active', seg.getAttribute('data-oal37-seg') === snap.cvdMode);
    }
    for (const mark of els.marks) {
      mark.classList.toggle('is-hit', f >= Number(mark.getAttribute('data-oal37-mark')));
    }

    // Sun glow brightens with ambient lux and is attenuated by the electrochromic lens.
    const transmittance = 1 - 0.86 * (snap.dimming / 5);
    const glow = clamp01(luxNorm * transmittance * 0.92);
    if (els.ambient) els.ambient.style.opacity = glow.toFixed(3);
  }`,
};
