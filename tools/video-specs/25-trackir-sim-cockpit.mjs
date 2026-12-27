// Blood Aura — Video Capture Spec 25: 6DoF TrackIR / OpenTrack & Sim-Racing Cockpit
//
// Mounts the real `mountTrackIrCockpitDemo` lab (site/js/trackir-cockpit-demo.js)
// into a fitted 1280x720 obsidian-glass cockpit layout, then drives the REAL
// sliders and profile pills across the full 3.5 s clip while the GT3 telemetry
// is stepped deterministically through a braking zone, downshifts, redline and
// the 15-LED SHIFT NOW flash:
//
//   • Frames  0–11  DCS Flight profile   — yaw/pitch/roll sweep opens a 165° look.
//   • Frames 12–26  GT3 Sim Racing Apex  — apex look-ahead sweep + REDLINE
//                    through the hairpin (poster frame 18).
//   • Frames 27–41  Elite Space profile  — 6DoF pitch/roll/yaw orbit while the
//                    15-LED bar strobes crimson on SHIFT NOW (frames 28–37).
//
// Telemetry is advanced in 0.5 s steps (alternating 0.42 / 0.58 s so the
// canvas 12 Hz shift-light strobe is visible frame-to-frame), starting just
// before the Turn 1 braking zone so every stat, LED and tire temp animates.

const CINEMA_CSS = `
  html, body {
    height: 100% !important;
    overflow: hidden !important;
    background: radial-gradient(circle at 20% 0%, rgba(220,38,38,0.15), transparent 45%),
                radial-gradient(circle at 85% 12%, rgba(56,189,248,0.12), transparent 45%),
                #05070d !important;
  }
  #studio-stage {
    width: 1280px !important;
    margin: 0 !important;
    padding: 4px 12px !important;
  }
  .tir-demo.clip-tir {
    margin: 0 !important;
    height: 712px !important;
    padding: 10px 14px 12px !important;
    border-radius: 20px !important;
    display: grid !important;
    grid-template-columns: minmax(0, 1.72fr) minmax(0, 1fr) !important;
    grid-template-rows: 30px 34px minmax(0, 1fr) 62px !important;
    grid-template-areas:
      "head head"
      "bar bar"
      "stage side"
      "strip side" !important;
    column-gap: 12px !important;
    row-gap: 8px !important;
    overflow: hidden !important;
  }
  .tir-demo.clip-tir *,
  .tir-demo.clip-tir *::before,
  .tir-demo.clip-tir *::after {
    transition: none !important;
  }

  /* ── Compact header row ─────────────────────────────────────────── */
  .clip-tir .tir-head {
    grid-area: head;
    flex-wrap: nowrap !important;
    align-items: center !important;
    gap: 10px !important;
  }
  .clip-tir .tir-kicker { display: none !important; }
  .clip-tir .tir-head-copy {
    max-width: none !important;
    min-width: 0;
    flex: 1 1 auto;
    display: flex;
    align-items: baseline;
    gap: 10px;
  }
  .clip-tir .tir-title {
    margin: 0 !important;
    font-size: 20px !important;
    line-height: 1 !important;
    white-space: nowrap;
  }
  .clip-tir .tir-title em { text-shadow: 0 0 14px rgba(255, 46, 88, 0.55); }
  .clip-tir .tir-sub { display: none !important; }
  .clip-tir .tir-badges { flex-wrap: nowrap !important; gap: 6px !important; }
  .clip-tir .tir-badge {
    min-height: 24px !important;
    padding: 3px 10px !important;
    font-size: 9px !important;
  }

  /* ── Toolbar: profile pills + actions ───────────────────────────── */
  .clip-tir .tir-toolbar {
    grid-area: bar;
    margin: 0 !important;
    flex-wrap: nowrap !important;
    gap: 8px !important;
  }
  .clip-tir .tir-profiles,
  .clip-tir .tir-actions {
    flex-wrap: nowrap !important;
    gap: 6px !important;
  }
  .clip-tir .tir-pill,
  .clip-tir .tir-btn {
    min-height: 30px !important;
    padding: 5px 13px !important;
    font-size: 10.5px !important;
    white-space: nowrap;
  }
  .clip-tir .tir-pill:hover,
  .clip-tir .tir-btn:hover { transform: none !important; }
  .clip-tir .tir-pill.is-active {
    color: #fff !important;
    border-color: rgba(255, 46, 88, 0.85) !important;
    background: linear-gradient(135deg, rgba(255, 46, 88, 0.38), rgba(56, 189, 248, 0.24)) !important;
    box-shadow: 0 0 20px rgba(255, 46, 88, 0.42), inset 0 0 12px rgba(255, 255, 255, 0.08) !important;
  }
  .clip-tir .tir-btn { min-height: 30px !important; font-size: 10px !important; }

  /* ── Cockpit canvas stage ───────────────────────────────────────── */
  .clip-tir .tir-stage {
    grid-area: stage;
    min-height: 0;
    display: flex;
    flex-direction: column;
    border-radius: 14px !important;
    box-shadow: inset 0 0 50px rgba(0, 0, 0, 0.7), 0 12px 34px rgba(0, 0, 0, 0.45) !important;
  }
  .clip-tir .tir-canvas {
    flex: 1 1 auto;
    height: 100% !important;
    min-height: 0;
    width: 100%;
    border-radius: 13px;
  }
  .clip-tir .tir-chip {
    padding: 4px 10px !important;
    font-size: 9px !important;
  }

  /* ── Telemetry strip under the stage ────────────────────────────── */
  .clip-tir .tir-strip {
    grid-area: strip;
    margin: 0 !important;
    gap: 6px !important;
    align-self: stretch;
  }
  .clip-tir .tir-stat {
    padding: 6px 8px !important;
    border-radius: 10px !important;
    align-content: center;
    row-gap: 1px !important;
  }
  .clip-tir .tir-stat span { font-size: 7.5px !important; }
  .clip-tir .tir-stat b { font-size: 15px !important; }
  .clip-tir .tir-stat i { font-size: 8.5px !important; }

  /* ── Right-hand column: tracking, UDP packet, tires ─────────────── */
  .clip-tir .tir-grid {
    grid-area: side;
    display: flex !important;
    flex-direction: column !important;
    gap: 8px !important;
    min-height: 0;
  }
  .clip-tir .tir-panel {
    flex: 1 1 auto;
    gap: 8px !important;
    padding: 11px 13px !important;
    border-radius: 14px !important;
    min-height: 0;
  }
  .clip-tir .tir-panel-head { flex-wrap: nowrap !important; }
  .clip-tir .tir-panel-title { font-size: 10.5px !important; }
  .clip-tir .tir-panel-tag { font-size: 9px !important; }
  /* The lab's tracking-panel tag is static from first mount; the live profile
     name is already shown in the pill, mode badge and canvas chip. */
  .clip-tir .tir-panel[aria-label="6DoF head tracking controls"] .tir-panel-tag {
    display: none !important;
  }

  .clip-tir .tir-sliders { gap: 7px !important; }
  .clip-tir .tir-slider-row {
    grid-template-columns: 82px minmax(0, 1fr) 46px !important;
    gap: 8px !important;
    font-size: 10.5px !important;
  }
  .clip-tir .tir-slider-value { font-size: 10.5px !important; }
  .clip-tir .tir-slider { height: 6px !important; }
  .clip-tir .tir-look-readout {
    padding: 6px 9px !important;
    gap: 2px 9px !important;
    font-size: 9px !important;
  }
  .clip-tir .tir-look-readout span { flex-basis: auto !important; font-size: 8px !important; }
  .clip-tir .tir-look-readout b { font-size: 14px !important; }
  .clip-tir .tir-shift-row { font-size: 9px !important; }
  .clip-tir .tir-shift-badge { padding: 3px 9px !important; font-size: 9px !important; }
  .clip-tir .tir-led-strip {
    gap: 3px !important;
    padding: 7px 8px !important;
    border-radius: 10px !important;
  }
  .clip-tir .tir-led { height: 12px !important; }
  /* Keep the DOM shift bar lit crimson on SHIFT NOW; the canvas bar carries
     the 12 Hz strobe so captured frames never show a half-dark LED strip. */
  .clip-tir .tir-led[data-state="crimson_flash"] {
    animation: none !important;
    opacity: 1 !important;
    filter: none !important;
  }

  .clip-tir .tir-hex {
    padding: 8px 10px !important;
    font-size: 9.6px !important;
    line-height: 1.55 !important;
    min-height: 0 !important;
    border-radius: 10px !important;
  }
  .clip-tir .tir-packet-readout { font-size: 9.2px !important; line-height: 1.45 !important; }

  .clip-tir .tir-tires {
    grid-template-columns: repeat(4, minmax(0, 1fr)) !important;
    gap: 6px !important;
  }
  .clip-tir .tir-tire { padding: 7px 8px !important; border-radius: 10px !important; }
  .clip-tir .tir-tire-corner { font-size: 8px !important; }
  .clip-tir .tir-tire b { font-size: 14px !important; }
  .clip-tir .tir-tire-caption { font-size: 8.5px !important; line-height: 1.4 !important; }

  .clip-tir .tir-hint { display: none !important; }

  /* Click ripple on profile switches */
  .clip-ripple {
    position: fixed;
    z-index: 99999;
    pointer-events: none;
    border-radius: 999px;
    border: 2px solid #ff2e58;
    box-shadow: 0 0 16px rgba(255, 46, 88, 0.85), inset 0 0 10px rgba(56, 189, 248, 0.55);
    transform: translate(-50%, -50%);
    animation: clipTirRipple 520ms cubic-bezier(0.16, 0.84, 0.28, 1) forwards;
  }
  @keyframes clipTirRipple {
    0% { width: 10px; height: 10px; opacity: 0.95; }
    100% { width: 96px; height: 60px; opacity: 0; }
  }
`;

const setupScript = `
  const ctrl = window.__studioController;
  if (!ctrl) throw new Error('TrackIR cockpit demo did not mount');
  const host = document.getElementById('studio-stage');

  const style = document.createElement('style');
  style.id = 'clip-tir-cinema-style';
  style.textContent = ${JSON.stringify(CINEMA_CSS)};
  document.head.appendChild(style);

  const root = ctrl.rootEl || host.querySelector('[data-tir-root]');
  if (!root) throw new Error('TrackIR demo root missing');
  root.classList.add('clip-tir');

  // Freeze the real-time loop: the step script drives every frame deterministically.
  if (typeof ctrl.stop === 'function') ctrl.stop();

  await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  if (typeof ctrl.resize === 'function') ctrl.resize();
  if (typeof ctrl.step === 'function') ctrl.step(0);
`;

const stepScript = `(t, frame, total) => {
  const ctrl = window.__studioController;
  if (!ctrl) return;
  const host = document.getElementById('studio-stage');
  const root = ctrl.rootEl || (host && host.querySelector('[data-tir-root]'));
  if (!root) return;
  const q = (sel) => root.querySelector(sel);

  const setSlider = (axis, value) => {
    const el = q('[data-tir-input="' + axis + '"]');
    if (!el) return;
    const min = Number(el.min);
    const max = Number(el.max);
    const clamped = Math.max(min, Math.min(max, value));
    el.value = String(Math.round(clamped * 2) / 2);
    el.dispatchEvent(new Event('input', { bubbles: true }));
  };

  const rippleAt = (el) => {
    if (!el) return;
    const r = el.getBoundingClientRect();
    const dot = document.createElement('span');
    dot.className = 'clip-ripple';
    dot.style.left = (r.left + r.width / 2) + 'px';
    dot.style.top = (r.top + r.height / 2) + 'px';
    document.body.appendChild(dot);
    setTimeout(() => dot.remove(), 560);
  };

  const clickProfile = (id) => {
    const btn = q('[data-tir-action="set-profile"][data-tir-profile="' + id + '"]');
    if (!btn) return;
    rippleAt(btn);
    btn.click();
  };

  const ease = (x) => {
    const c = Math.max(0, Math.min(1, x));
    return c * c * (3 - 2 * c);
  };

  let yaw = 0;
  let pitch = 0;
  let roll = 0;

  if (frame <= 11) {
    // ── Phase 1 · DCS Flight: yaw left → hard right + pitch/roll look ──
    if (frame === 0) {
      const btn = q('[data-tir-action="set-profile"][data-tir-profile="FLIGHT_DCS"]');
      if (btn) btn.click();
    }
    const u = frame / 11;
    yaw = -12 + 46 * ease(u);
    pitch = 2 + 22 * Math.sin(u * Math.PI * 0.8);
    roll = -6 * Math.sin(u * Math.PI);
  } else if (frame <= 26) {
    // ── Phase 2 · GT3 Sim Racing Apex: apex look-ahead sweep ──────────
    if (frame === 12) clickProfile('SIM_RACING_APEX');
    const u = (frame - 12) / 14;
    yaw = -34 + 68 * Math.sin(u * Math.PI / 2);
    pitch = 4 + 18 * Math.sin(u * Math.PI);
    roll = 10 * Math.sin(u * Math.PI * 2);
  } else {
    // ── Phase 3 · Elite Space: 6DoF yaw/pitch/roll orbit ──────────────
    if (frame === 27) clickProfile('SPACE_ELITE');
    const v = (frame - 27) / 14;
    yaw = 30 - 62 * ease(v);
    pitch = -20 + 44 * Math.sin(v * Math.PI);
    roll = -14 + 28 * ease(v);
  }

  setSlider('yaw', yaw);
  setSlider('pitch', pitch);
  setSlider('roll', roll);

  // Advance the real GT3 telemetry: start just before Turn 1 braking, then
  // 0.42 s / 0.58 s alternating steps (0.5 s average) so the 12 Hz canvas
  // shift-light strobe alternates bright/dim during the SHIFT NOW zone.
  if (typeof ctrl.step === 'function') {
    if (frame === 0) ctrl.step(6240);
    else ctrl.step(frame % 2 === 1 ? 420 : 580);
  }
  if (typeof ctrl.render === 'function') ctrl.render();
}`;

export default {
  id: '25-trackir-sim-cockpit',
  title: '6DoF TrackIR / OpenTrack & Sim-Racing Cockpit',
  category: 'Gaming',
  summary: '48-byte UDP :4242 head tracking, amplified yaw curves, 15-LED shift lights, and GT3 telemetry.',
  path: '/__studio.html?title=TrackIR+Sim+Cockpit',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 18,
  mountLab: {
    modulePath: './js/trackir-cockpit-demo.js',
    exportName: 'mountTrackIrCockpitDemo',
    options: {},
  },
  setupScript,
  stepScript,
};
