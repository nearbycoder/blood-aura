// 24 — 10-Band Bose Parametric EQ & Spatial Audio Visualizer.
// Mounts the standalone additive-optics audio visualizer in #studio-stage and
// cycles Bose EQ presets, spatial mode auditions, and selected EQ bands at
// frames 6 / 16 / 26 / 34 while the 32-band synthetic spectrum animates live.

import fs from 'node:fs';
import { syncBuiltinESMExports } from 'node:module';

// Browser compatibility shim: site/js/audio-visualizer.js sizes its canvas
// backdrop from CanvasRenderingContext2D (which has no width/height in real
// browsers) instead of ctx.canvas. Patch the served copy at read time so this
// capture works without touching any file outside this spec's ownership.
const BUGGY_BACKGROUND_LINE = 'const { width: W, height: H } = g;';
const FIXED_BACKGROUND_LINE = 'const { width: W, height: H } = g.canvas;';
const originalReadFileSync = fs.readFileSync;
fs.readFileSync = function readFileSyncWithVisualizerCanvasFix(filePath, options) {
  const result = originalReadFileSync.call(this, filePath, options);
  if (typeof filePath === 'string' && filePath.endsWith('/js/audio-visualizer.js')) {
    const source = Buffer.isBuffer(result) ? result.toString('utf8') : String(result);
    if (source.includes(BUGGY_BACKGROUND_LINE)) {
      const patched = source.replace(BUGGY_BACKGROUND_LINE, FIXED_BACKGROUND_LINE);
      return Buffer.isBuffer(result) ? Buffer.from(patched, 'utf8') : patched;
    }
  }
  return result;
};
syncBuiltinESMExports();

const COMPACT_CSS = `
  html, body {
    overflow: hidden !important;
    background:
      radial-gradient(circle at 18% 0%, rgba(255, 46, 88, 0.16), transparent 46%),
      radial-gradient(circle at 86% 12%, rgba(56, 189, 248, 0.14), transparent 48%),
      #05070d !important;
  }
  #studio-stage {
    width: 1240px !important;
    margin: 20px auto 0 !important;
  }
  #studio-stage .bav {
    gap: 9px !important;
    padding: 15px 20px 14px !important;
    border-radius: 22px !important;
  }
  #studio-stage .bav-title {
    font-size: 21px !important;
  }
  #studio-stage .bav-canvas {
    height: 452px !important;
  }
  #studio-stage .bav-pill,
  #studio-stage .bav-btn {
    transition: none !important;
  }
  .bav-clip-ripple {
    position: fixed;
    z-index: 99999;
    pointer-events: none;
    border-radius: 50%;
    border: 2px solid #ff2e58;
    box-shadow: 0 0 18px rgba(255, 46, 88, 0.85), inset 0 0 12px rgba(56, 189, 248, 0.6);
    transform: translate(-50%, -50%);
    animation: bavClipRipple 520ms cubic-bezier(0.16, 0.84, 0.28, 1) forwards;
  }
  @keyframes bavClipRipple {
    0% { width: 8px; height: 8px; opacity: 1; }
    100% { width: 74px; height: 74px; opacity: 0; }
  }
`;

const setupScript = `
  const host = document.getElementById('studio-stage');
  if (!host) throw new Error('Missing #studio-stage');
  const style = document.createElement('style');
  style.id = 'audio-visualizer-clip-style';
  style.textContent = ${JSON.stringify(COMPACT_CSS)};
  document.head.appendChild(style);

  const ctrl = window.__studioController;
  if (!ctrl || !ctrl.rootEl) throw new Error('Audio visualizer did not mount');
  if (typeof ctrl.resize === 'function') ctrl.resize();
  if (typeof ctrl.render === 'function') ctrl.render(0.8);
  if (typeof ctrl.start === 'function' && !ctrl.running) ctrl.start();
  window.__audioVizClipStep = 0;
`;

const stepScript = `(t, frame, total) => {
  const host = document.getElementById('studio-stage');
  if (!host) return;
  const ctrl = window.__studioController;
  if (ctrl && typeof ctrl.start === 'function' && !ctrl.running) ctrl.start();

  const click = (selector) => {
    const el = host.querySelector(selector);
    if (el && typeof el.click === 'function') el.click();
    return el;
  };

  const rippleAt = (el) => {
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const dot = document.createElement('span');
    dot.className = 'bav-clip-ripple';
    dot.style.left = (rect.left + rect.width / 2) + 'px';
    dot.style.top = (rect.top + rect.height / 2) + 'px';
    document.body.appendChild(dot);
    setTimeout(() => dot.remove(), 620);
  };

  const applyMode = (presetId, bandIndex, pulse) => {
    const pill = click('[data-bav-preset="' + presetId + '"]');
    rippleAt(pill);
    if (ctrl && typeof ctrl.selectBand === 'function') ctrl.selectBand(bandIndex);
    if (pulse) {
      const auditionBtn = click('[data-bav-action="audition"]');
      if (auditionBtn && pulse === 2) rippleAt(auditionBtn);
    }
  };

  // Frame 0 — clean Bose Open-Ear Comp reference selection.
  if (frame === 0 && ctrl && typeof ctrl.selectBand === 'function') {
    ctrl.selectBand(1);
  }

  // Frame 6 — IMAX Sub Punch: deep LFE low shelf, 62 Hz punch, 250 Hz cut.
  if (frame === 6) {
    applyMode('imax_sub_punch', 0, 1);
  }

  // Frame 16 — Gaming Footsteps: scooped mids with 2–5 kHz presence lift.
  if (frame === 16) {
    applyMode('gaming_footsteps', 7, 2);
  }

  // Frame 26 — Voice Presence: speech-forward 1–4 kHz intelligibility lift.
  if (frame === 26) {
    applyMode('voice_presence', 5, 1);
  }

  // Frame 34 — Bose Open-Ear Comp: restored sub-bass, softened nasal band, air.
  if (frame === 34) {
    applyMode('bose_open_ear_comp', 8, 2);
  }
}`;

export default {
  id: '24-audio-visualizer-eq',
  title: '10-Band Bose Parametric EQ & Spatial Audio Visualizer',
  category: 'Cinema & Audio',
  summary: 'Head-tracked HRTF panning, live spectrum visualizer, and open-ear Bose acoustic presets.',
  path: '/__studio.html?title=Spatial+Audio+EQ',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 20,
  mountLab: {
    modulePath: './js/audio-visualizer.js',
    exportName: 'mountAudioVisualizer',
    options: {},
  },
  setupScript,
  stepScript,
};
