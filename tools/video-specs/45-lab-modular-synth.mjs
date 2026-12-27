// 45 — 3D Modular Patch-Cable Synth Lab.
// Mounts the 5-bay obsidian modular rack in #studio-stage, fits it inside the
// 1280x720 capture viewport, then cycles all four synth patches (Obsidian Pad,
// Crimson Acid, Prism Arp, Ambient Drone) while sweeping cutoff / resonance /
// LFO rate, toggling a catenary patch cable, and triggering harmonic notes
// across the VCO / VCF / LFO / ADSR / REVERB bays so the 16-bar oscilloscope
// ribbon dances throughout the clip.

const COMPACT_CSS = `
  html, body {
    margin: 0 !important;
    padding: 0 !important;
    overflow: hidden !important;
    background:
      radial-gradient(circle at 18% 0%, rgba(255, 46, 88, 0.16), transparent 46%),
      radial-gradient(circle at 86% 12%, rgba(56, 189, 248, 0.14), transparent 48%),
      #05070d !important;
  }
  #studio-stage {
    width: 1240px !important;
    margin: 12px auto 0 !important;
    padding: 0 !important;
  }
  #studio-stage .msl {
    width: 1240px !important;
    max-width: none !important;
    margin: 0 !important;
    padding: 12px 16px 10px !important;
    border-radius: 22px !important;
  }
  #studio-stage .msl *,
  #studio-stage .msl *::before,
  #studio-stage .msl *::after {
    transition: none !important;
  }

  /* Header */
  #studio-stage .msl-head {
    align-items: center !important;
    margin-bottom: 10px !important;
    gap: 12px !important;
  }
  #studio-stage .msl-eyebrow {
    font-size: 9px !important;
    margin-bottom: 3px !important;
  }
  #studio-stage .msl-title {
    font-size: 26px !important;
    line-height: 1.08 !important;
    margin-bottom: 3px !important;
  }
  #studio-stage .msl-subtitle {
    font-size: 11.5px !important;
    line-height: 1.38 !important;
    max-width: 88ch !important;
  }
  #studio-stage .msl-btn,
  #studio-stage .msl-arcade-link {
    min-height: 28px !important;
    padding: 5px 11px !important;
    font-size: 10.5px !important;
  }

  /* Preset pills */
  #studio-stage .msl-presets {
    margin-bottom: 10px !important;
    gap: 7px !important;
  }
  #studio-stage .msl-presets-label {
    font-size: 8.5px !important;
  }
  #studio-stage .msl-preset-pill {
    min-height: 28px !important;
    padding: 4px 11px !important;
    font-size: 10.5px !important;
  }

  /* Rack: oscilloscope + five bays + cable overlay */
  #studio-stage .msl-rack {
    gap: 10px !important;
    margin-bottom: 10px !important;
  }
  #studio-stage .msl-scope-head {
    padding: 7px 12px 0 !important;
    font-size: 8.5px !important;
  }
  #studio-stage .msl-scope {
    height: 174px !important;
  }
  #studio-stage .msl-bays {
    gap: 9px !important;
    padding-bottom: 16px !important;
  }
  #studio-stage .msl-bay {
    min-height: 194px !important;
    padding: 10px 9px 11px !important;
    gap: 6px !important;
    border-radius: 13px !important;
  }
  #studio-stage .msl-bay-name {
    font-size: 14px !important;
  }
  #studio-stage .msl-bay-label {
    font-size: 8px !important;
  }
  #studio-stage .msl-bay-role {
    font-size: 8.5px !important;
    line-height: 1.28 !important;
    min-height: 22px !important;
  }
  #studio-stage .msl-knobs {
    padding: 4px 0 2px !important;
    gap: 5px !important;
  }
  #studio-stage .msl-knob {
    gap: 4px !important;
  }
  #studio-stage .msl-knob-dial {
    width: 28px !important;
    height: 28px !important;
  }
  #studio-stage .msl-knob-label {
    font-size: 7.5px !important;
  }
  #studio-stage .msl-jack {
    font-size: 7.5px !important;
  }
  #studio-stage .msl-cables {
    inset: 0 0 16px 0 !important;
    height: calc(100% - 16px) !important;
  }

  /* Filter / LFO sliders */
  #studio-stage .msl-controls {
    padding: 10px 12px !important;
    gap: 12px !important;
    border-radius: 13px !important;
  }
  #studio-stage .msl-control {
    gap: 4px !important;
  }
  #studio-stage .msl-control-label {
    font-size: 9px !important;
  }
  #studio-stage .msl-control-value {
    font-size: 11px !important;
  }
  #studio-stage .msl-slider {
    height: 18px !important;
  }

  /* Footer */
  #studio-stage .msl-foot {
    margin-top: 8px !important;
  }
  #studio-stage .msl-status {
    font-size: 11px !important;
    min-height: 15px !important;
  }
  #studio-stage .msl-hint {
    font-size: 9px !important;
  }

  /* Note-trigger ripple over the active rack bay */
  .msl-clip-ring {
    position: fixed;
    z-index: 99999;
    pointer-events: none;
    border-radius: 14px;
    border: 2px solid var(--ring, #ff2e58);
    box-shadow: 0 0 22px var(--ring, #ff2e58), inset 0 0 14px rgba(255, 255, 255, 0.25);
    transform: translate(-50%, -50%);
    animation: mslClipRing 520ms cubic-bezier(0.16, 0.84, 0.28, 1) forwards;
  }
  @keyframes mslClipRing {
    0% { width: 14px; height: 14px; opacity: 0.95; }
    100% { width: 240px; height: 210px; opacity: 0; }
  }
`;

const setupScript = `
  const host = document.getElementById('studio-stage');
  if (!host) throw new Error('Missing #studio-stage');
  window.scrollTo(0, 0);

  const styleId = 'modular-synth-lab-clip-style';
  if (!document.getElementById(styleId)) {
    const style = document.createElement('style');
    style.id = styleId;
    style.textContent = ${JSON.stringify(COMPACT_CSS)};
    document.head.appendChild(style);
  }

  const ctrl = window.__studioController;
  if (!ctrl || typeof ctrl.selectPreset !== 'function') throw new Error('Modular synth lab did not mount');
  ctrl.selectPreset('obsidian_pad');
  if (typeof ctrl.toggleCable === 'function') {
    for (const id of ['vco-vcf', 'vcf-reverb', 'lfo-vcf', 'adsr-reverb', 'lfo-reverb', 'adsr-vco']) {
      ctrl.toggleCable(id, true);
    }
  }
`;

const stepScript = `(t, frame, total) => {
  const host = document.getElementById('studio-stage');
  if (!host) return;
  const ctrl = window.__studioController;
  if (!ctrl) return;

  const clamp01 = (v) => Math.min(1, Math.max(0, v));
  const lerp = (a, b, k) => a + (b - a) * clamp01(k);
  const lerpLog = (a, b, k) => a * Math.pow(b / a, clamp01(k));
  const ease = (k) => {
    const u = clamp01(k);
    return u < 0.5 ? 2 * u * u : 1 - Math.pow(-2 * u + 2, 2) / 2;
  };

  const ringAt = (el) => {
    if (!el) return;
    const rect = el.getBoundingClientRect();
    if (!rect.width) return;
    const ring = document.createElement('span');
    ring.className = 'msl-clip-ring';
    const color = getComputedStyle(el).getPropertyValue('--module-color').trim() || '#ff2e58';
    ring.style.setProperty('--ring', color);
    ring.style.left = (rect.left + rect.width / 2) + 'px';
    ring.style.top = (rect.top + rect.height / 2) + 'px';
    document.body.appendChild(ring);
    setTimeout(() => ring.remove(), 560);
  };

  const trigger = (moduleId, frequency, velocity) => {
    const note = typeof ctrl.triggerNote === 'function'
      ? ctrl.triggerNote({ module: moduleId, frequency, velocity: velocity ?? 0.9 })
      : null;
    ringAt(host.querySelector('[data-msl-module="' + moduleId + '"]'));
    return note;
  };

  const setParam = (key, value) => {
    if (typeof ctrl.setParam === 'function') ctrl.setParam(key, value);
  };

  const selectPreset = (id) => {
    if (typeof ctrl.selectPreset === 'function') ctrl.selectPreset(id);
    const pill = host.querySelector('[data-msl-preset="' + id + '"]');
    if (pill) {
      const rect = pill.getBoundingClientRect();
      const dot = document.createElement('span');
      dot.className = 'msl-clip-ring';
      dot.style.setProperty('--ring', getComputedStyle(pill).getPropertyValue('--preset-color').trim() || '#ff2e58');
      dot.style.borderRadius = '999px';
      dot.style.left = (rect.left + rect.width / 2) + 'px';
      dot.style.top = (rect.top + rect.height / 2) + 'px';
      document.body.appendChild(dot);
      setTimeout(() => dot.remove(), 560);
    }
  };

  /* ── Phase A · frames 0–11 · Obsidian Pad (violet saw pad) ────────────── */
  if (frame <= 11) {
    const u = ease(frame / 11);
    setParam('cutoff', lerpLog(1100, 5600, u));
    setParam('resonance', lerp(0.24, 0.48, u));
    setParam('lfoRate', lerp(0.65, 1.35, u));
    if (frame === 0) trigger('VCO', 110.0);
    if (frame === 3) trigger('VCF', 164.81);
    // Unpatch the gold LFO → REVERB catenary, then re-patch it three frames later.
    if (frame === 5 && typeof ctrl.toggleCable === 'function') ctrl.toggleCable('lfo-reverb', false);
    if (frame === 6) trigger('LFO', 220.0);
    if (frame === 9) {
      if (typeof ctrl.toggleCable === 'function') ctrl.toggleCable('lfo-reverb', true);
      trigger('ADSR', 293.66);
    }
    if (frame === 11) trigger('REVERB', 329.63);
    return;
  }

  /* ── Phase B · frames 12–21 · Crimson Acid (resonant 303 sweep) ───────── */
  if (frame <= 21) {
    if (frame === 12) {
      selectPreset('crimson_acid');
      trigger('VCF', 174.61, 1.0);
    }
    const u = ease((frame - 12) / 9);
    setParam('cutoff', lerpLog(420, 3900, u));
    setParam('resonance', lerp(0.78, 0.9, Math.sin(u * Math.PI)));
    setParam('lfoRate', lerp(3.2, 6.6, u));
    if (frame === 14) trigger('VCO', 220.0, 1.0);
    if (frame === 16) trigger('LFO', 261.63, 1.0);
    if (frame === 18) trigger('ADSR', 329.63, 1.0);
    if (frame === 20) trigger('REVERB', 440.0, 1.0);
    return;
  }

  /* ── Phase C · frames 22–33 · Prism Arp (bright cyan square arp) ──────── */
  if (frame <= 33) {
    if (frame === 22) {
      selectPreset('prism_arp');
      trigger('VCO', 440.0, 1.0);
    }
    const u = ease((frame - 22) / 11);
    setParam('cutoff', lerpLog(2400, 8200, u));
    setParam('resonance', lerp(0.42, 0.6, u));
    setParam('lfoRate', lerp(5.0, 9.2, u));
    if (frame === 24) trigger('VCF', 554.37, 1.0);
    if (frame === 26) trigger('LFO', 659.25, 1.0);
    if (frame === 28) trigger('ADSR', 880.0, 1.0);
    if (frame === 30) trigger('REVERB', 659.25, 1.0);
    if (frame === 32) trigger('LFO', 880.0, 1.0);
    return;
  }

  /* ── Phase D · frames 34–38 · Ambient Drone (emerald triangle tide) ───── */
  if (frame <= 38) {
    if (frame === 34) {
      selectPreset('ambient_drone');
      trigger('REVERB', 65.41, 0.9);
    }
    const u = ease((frame - 34) / 4);
    setParam('cutoff', lerpLog(800, 2300, u));
    setParam('resonance', lerp(0.2, 0.42, u));
    setParam('lfoRate', lerp(0.25, 1.4, u));
    if (frame === 36) trigger('VCO', 98.0, 0.9);
    if (frame === 38) trigger('ADSR', 130.81, 0.9);
    return;
  }

  /* ── Phase E · frames 39–41 · Prism Arp sparkle finale ────────────────── */
  const u = ease((frame - 39) / 2);
  if (frame === 39) {
    selectPreset('prism_arp');
    trigger('VCO', 880.0, 1.0);
  }
  setParam('cutoff', lerpLog(5600, 8600, u));
  setParam('resonance', 0.52);
  setParam('lfoRate', 8.6);
  if (frame === 40) trigger('VCF', 659.25, 1.0);
  if (frame === 41) {
    setParam('cutoff', 8600);
    trigger('LFO', 1318.51, 1.0);
  }
}`;

export default {
  id: '45-lab-modular-synth',
  title: '3D Modular Patch-Cable Synth Lab',
  category: 'Cinema & Audio',
  summary: '5-bay modular rack with glowing catenary SVG patch cables, interactive filter/LFO controls, and 16-bar oscilloscope.',
  path: '/__studio.html?title=Modular+Synth+Lab',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 27,
  mountLab: {
    modulePath: './js/modular-synth-lab.js',
    exportName: 'mountModularSynthLab',
    options: {
      presetId: 'obsidian_pad',
      scopeWidth: 1210,
      scopeHeight: 174,
    },
  },
  setupScript,
  stepScript,
};
