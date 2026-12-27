// Blood Aura — Video Capture Spec 44: 3D Holographic Earth & Flight Arcs Lab
//
// Mounts the real `mountGlobeEarthLab` lab (site/js/globe-earth-lab.js) into a
// fitted 1280x720 obsidian-glass layout, then drives the REAL beacon buttons,
// aurora toggle and globe drag control across the full 3.5 s clip while the
// orbital satellites, great-circle arcs and polar aurora animate deterministically:
//
//   • Frames  0–9   Tokyo        — rotate the globe to face Japan, 3 routes + aurora ON.
//   • Frames 10–21  London       — drag to Europe; aurora toggled OFF (16–19) then ON (20+).
//   • Frames 22–29  New York     — drag to North America; aurora ON.
//   • Frames 30–41  Sydney       — drag to Australia; 2 routes + polar aurora rings ON.

const CINEMA_CSS = `
  html, body {
    height: 100% !important;
    margin: 0 !important;
    overflow: hidden !important;
    background: radial-gradient(circle at 20% 0%, rgba(220,38,38,0.15), transparent 45%),
                radial-gradient(circle at 85% 12%, rgba(56,189,248,0.12), transparent 45%),
                #05070d !important;
  }
  #studio-stage {
    width: 1280px !important;
    margin: 0 !important;
    padding: 4px 12px !important;
    box-sizing: border-box !important;
  }
  .gel.clip-gel {
    width: 100% !important;
    height: 712px !important;
    box-sizing: border-box !important;
    padding: 12px 16px !important;
    border-radius: 20px !important;
    gap: 10px 14px !important;
    grid-template-columns: 642px minmax(0, 1fr) !important;
    grid-template-rows: 34px minmax(0, 1fr) !important;
    grid-template-areas:
      "head head"
      "stage side" !important;
    overflow: hidden !important;
  }
  .gel.clip-gel *,
  .gel.clip-gel *::before,
  .gel.clip-gel *::after {
    transition: none !important;
  }

  /* ── Compact header row ─────────────────────────────────────────── */
  .gel.clip-gel .gel-head {
    grid-area: head;
    flex-wrap: nowrap !important;
    align-items: center !important;
    gap: 10px !important;
    min-height: 0 !important;
  }
  .gel.clip-gel .gel-head > div:first-child {
    display: flex;
    align-items: baseline;
    gap: 10px;
    min-width: 0;
    flex: 1 1 auto;
  }
  .gel.clip-gel .gel-kicker {
    font-size: 9px !important;
    letter-spacing: 0.16em !important;
    white-space: nowrap;
  }
  .gel.clip-gel .gel-title {
    margin: 0 !important;
    font-size: 21px !important;
    line-height: 1 !important;
    white-space: nowrap;
  }
  .gel.clip-gel .gel-title em { text-shadow: 0 0 14px rgba(255, 46, 88, 0.55); }
  .gel.clip-gel .gel-sub { display: none !important; }
  .gel.clip-gel .gel-head-actions {
    flex-wrap: nowrap !important;
    gap: 6px !important;
  }
  .gel.clip-gel .gel-toggle {
    min-height: 28px !important;
    padding: 4px 11px !important;
    font-size: 10.5px !important;
  }
  .gel.clip-gel .gel-toggle b { font-size: 9px !important; }
  .gel.clip-gel .gel-launch {
    min-height: 28px !important;
    padding: 4px 12px !important;
    font-size: 10.5px !important;
  }
  .gel.clip-gel .gel-toggle:hover,
  .gel.clip-gel .gel-launch:hover { transform: none !important; }

  /* ── Globe stage ────────────────────────────────────────────────── */
  .gel.clip-gel .gel-stage {
    grid-area: stage;
    width: 100% !important;
    height: 100% !important;
    aspect-ratio: auto !important;
    margin: 0 !important;
    border-radius: 18px !important;
    box-shadow: inset 0 0 60px rgba(56, 189, 248, 0.08), 0 12px 34px rgba(0, 0, 0, 0.45) !important;
  }
  .gel.clip-gel .gel-canvas {
    width: 100% !important;
    height: 100% !important;
    display: block !important;
  }
  .gel.clip-gel .gel-beacon {
    font-size: 11.5px !important;
    padding: 5px 11px 5px 7px !important;
    gap: 6px !important;
    border-width: 1.5px !important;
  }
  .gel.clip-gel .gel-beacon-dot {
    width: 8px !important;
    height: 8px !important;
  }
  .gel.clip-gel .gel-beacon.is-selected {
    transform: translate(-50%, -50%) scale(1.14);
    z-index: 3;
  }
  .gel.clip-gel .gel-readout {
    left: 14px !important;
    right: 14px !important;
    bottom: 14px !important;
    padding: 9px 13px !important;
    font-size: 10.5px !important;
    border-radius: 12px !important;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  /* ── Right-hand column: selected hub + great-circle routes ──────── */
  .gel.clip-gel .gel-footer {
    grid-area: side;
    display: flex !important;
    flex-direction: column !important;
    gap: 12px !important;
    grid-template-columns: none !important;
    min-width: 0;
    min-height: 0;
  }
  .gel.clip-gel .gel-panel {
    padding: 16px 18px !important;
    border-radius: 16px !important;
    gap: 9px !important;
    min-width: 0;
  }
  .gel.clip-gel .gel-footer .gel-panel:first-child { flex: 0 0 auto; }
  .gel.clip-gel .gel-footer .gel-panel:last-child { flex: 1 1 auto; min-height: 0; }
  .gel.clip-gel .gel-panel h3 {
    font-size: 10.5px !important;
    letter-spacing: 0.16em !important;
  }
  .gel.clip-gel .gel-city-name {
    font-size: 38px !important;
    line-height: 1.02 !important;
  }
  .gel.clip-gel .gel-city-meta {
    font-size: 13px !important;
    line-height: 1.65 !important;
  }
  .gel.clip-gel .gel-routes {
    flex: 1 1 auto;
    align-content: center;
    gap: 13px !important;
  }
  .gel.clip-gel .gel-route {
    padding: 15px 15px !important;
    font-size: 15.5px !important;
    border-radius: 12px !important;
  }
  .gel.clip-gel .gel-route b { font-size: 13.5px !important; }
  .gel.clip-gel .gel-route-dot { width: 8px; height: 8px; }

  /* Click ripple on beacon / aurora switches */
  .clip-ripple {
    position: fixed;
    z-index: 99999;
    pointer-events: none;
    border-radius: 999px;
    border: 2px solid #ff2e58;
    box-shadow: 0 0 16px rgba(255, 46, 88, 0.85), inset 0 0 10px rgba(56, 189, 248, 0.55);
    transform: translate(-50%, -50%);
    animation: clipGlobeRipple 480ms cubic-bezier(0.16, 0.84, 0.28, 1) forwards;
  }
  @keyframes clipGlobeRipple {
    0% { width: 10px; height: 10px; opacity: 0.95; }
    100% { width: 84px; height: 48px; opacity: 0; }
  }
`;

const setupScript = `
  const ctrl = window.__studioController;
  if (!ctrl) throw new Error('Globe Earth lab did not mount');
  const host = document.getElementById('studio-stage');
  if (!host) throw new Error('Studio stage missing');

  const style = document.createElement('style');
  style.id = 'clip-44-globe-earth-cinema-style';
  style.textContent = ${JSON.stringify(CINEMA_CSS)};
  document.head.appendChild(style);

  const root = host.querySelector('[data-gel-root]');
  if (!root) throw new Error('Globe Earth lab root missing');
  root.classList.add('clip-gel');

  // Draw the 720x720 globe canvas at the fitted stage resolution so every ring,
  // arc label and satellite dot is crisp at 1280x720.
  const canvas = root.querySelector('[data-gel-canvas]');
  if (canvas) {
    canvas.width = 720;
    canvas.height = 720;
  }

  await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
`;

const stepScript = `(t, frame, total) => {
  const ctrl = window.__studioController;
  if (!ctrl) return;
  const host = document.getElementById('studio-stage');
  const root = ctrl.rootEl || (host && host.querySelector('[data-gel-root]'));
  if (!root) return;

  const stage = root.querySelector('[data-gel-stage]');
  const q = (sel) => root.querySelector(sel);

  const CITIES = {
    tokyo: { lon: 139.6503, pitch: -0.24 },
    london: { lon: -0.1278, pitch: -0.2 },
    'new-york': { lon: -74.006, pitch: -0.24 },
    sydney: { lon: 151.2093, pitch: -0.28 },
  };

  const rippleAt = (el) => {
    if (!el) return;
    const r = el.getBoundingClientRect();
    if (r.width === 0 && r.height === 0) return;
    const dot = document.createElement('span');
    dot.className = 'clip-ripple';
    dot.style.left = (r.left + r.width / 2) + 'px';
    dot.style.top = (r.top + r.height / 2) + 'px';
    document.body.appendChild(dot);
    setTimeout(() => dot.remove(), 520);
  };

  // Rotate the real globe with a pointer drag on the stage so the target hub
  // sits on the visible hemisphere, using the controller's live yaw/pitch.
  const rotateTo = (cityId) => {
    if (!stage || typeof ctrl.getState !== 'function') return;
    const city = CITIES[cityId];
    if (!city) return;
    const state = ctrl.getState();
    const TAU = Math.PI * 2;
    const targetYaw = -city.lon * Math.PI / 180;
    let diff = ((targetYaw - state.yaw + Math.PI) % TAU + TAU) % TAU - Math.PI;
    const dx = -diff / 0.008;
    const dy = (city.pitch - state.pitch) / 0.006;
    const rect = stage.getBoundingClientRect();
    const sx = rect.left + rect.width / 2;
    const sy = rect.top + rect.height / 2;
    const fire = (type, x, y) => {
      stage.dispatchEvent(new PointerEvent(type, {
        bubbles: true,
        cancelable: true,
        pointerId: 7,
        pointerType: 'mouse',
        isPrimary: true,
        clientX: x,
        clientY: y,
        buttons: type === 'pointerdown' || type === 'pointermove' ? 1 : 0,
      }));
    };
    fire('pointerdown', sx, sy);
    fire('pointermove', sx + dx * 0.5, sy + dy * 0.5);
    fire('pointermove', sx + dx, sy + dy);
    fire('pointerup', sx + dx, sy + dy);
  };

  const selectCity = (cityId) => {
    const btn = q('[data-gel-city="' + cityId + '"]');
    if (!btn) return;
    rippleAt(btn);
    btn.click();
  };

  const toggleAurora = () => {
    const btn = q('[data-gel-action="aurora"]') || q('[data-gel-aurora]');
    if (!btn) return;
    rippleAt(btn);
    btn.click();
  };

  if (frame === 0) {
    rotateTo('tokyo');
    selectCity('tokyo');
  } else if (frame === 10) {
    rotateTo('london');
    selectCity('london');
  } else if (frame === 16) {
    toggleAurora(); // Aurora OFF
  } else if (frame === 20) {
    toggleAurora(); // Aurora ON
  } else if (frame === 22) {
    rotateTo('new-york');
    selectCity('new-york');
  } else if (frame === 30) {
    rotateTo('sydney');
    selectCity('sydney');
  }
}`;

export default {
  id: '44-lab-globe-earth',
  title: '3D Holographic Earth & Flight Arcs Lab',
  category: 'Blood XR Worlds',
  summary: 'Interactive great-circle flight paths, 6 global city beacons, polar aurora rings, and live orbital satellites.',
  path: '/__studio.html?title=Holographic+Earth+Lab',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 800,
  posterFrameIndex: 35,
  mountLab: {
    modulePath: './js/globe-earth-lab.js',
    exportName: 'mountGlobeEarthLab',
    options: {
      selectedCityId: 'tokyo',
      aurora: true,
      orbit: true,
    },
  },
  setupScript,
  stepScript,
};
