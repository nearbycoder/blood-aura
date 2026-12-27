// Blood Aura — 6-Layer XREAL Aura Stack & Protocol Explorer demo clip spec.
// Click-through choreography: highlights architecture layers at frames 5/14/23,
// then flips to the 24-tool protocol explorer and filters by Hardware at frame 32.

const CINEMA_CSS = `
  html, body {
    overflow: hidden !important;
    background: radial-gradient(circle at 20% 0%, rgba(220,38,38,0.16), transparent 45%),
                radial-gradient(circle at 85% 15%, rgba(56,189,248,0.13), transparent 45%),
                #05070d !important;
  }
  #studio-stage {
    width: 1240px !important;
    height: 704px !important;
    margin: 8px auto 0 !important;
  }
  .arch-explorer.clip-compact {
    margin: 0 !important;
    padding: 13px 18px 14px !important;
    border-radius: 24px !important;
    height: 702px !important;
    overflow: hidden !important;
  }
  .arch-explorer.clip-compact *,
  .arch-explorer.clip-compact *::before,
  .arch-explorer.clip-compact *::after {
    transition: none !important;
    animation: none !important;
  }

  /* ── Compact header ─────────────────────────────────────────── */
  .clip-compact .arch-head {
    grid-template-columns: minmax(0, 1fr) 280px !important;
    gap: 16px !important;
    align-items: center !important;
  }
  .clip-compact .arch-eyebrow {
    margin-bottom: 4px !important;
    font-size: 8.5px !important;
  }
  .clip-compact .arch-title {
    margin-bottom: 4px !important;
    font-size: 25px !important;
    line-height: 1.04 !important;
  }
  .clip-compact .arch-lede {
    font-size: 11px !important;
    line-height: 1.45 !important;
    display: -webkit-box !important;
    -webkit-line-clamp: 2 !important;
    -webkit-box-orient: vertical !important;
    overflow: hidden !important;
  }
  .clip-compact .arch-live-card {
    gap: 3px !important;
    padding: 9px 12px !important;
  }
  .clip-compact .arch-live-label { font-size: 8.5px !important; }
  .clip-compact .arch-live-card strong { font-size: 15px !important; }
  .clip-compact .arch-live-card [data-arch-live-meta] { font-size: 9px !important; }

  /* ── Section chrome ─────────────────────────────────────────── */
  .clip-compact .arch-section {
    margin-top: 10px !important;
    padding-top: 10px !important;
  }
  .clip-compact .arch-section-head {
    margin-bottom: 8px !important;
    align-items: center !important;
  }
  .clip-compact .arch-kicker {
    margin-bottom: 2px !important;
    font-size: 8.5px !important;
  }
  .clip-compact .arch-section-title { font-size: 17px !important; }
  .clip-compact .arch-section-note { font-size: 10.5px !important; }

  /* ── Mode switching ─────────────────────────────────────────── */
  .clip-compact .arch-stat-row { display: none !important; }
  .clip-layers .arch-section[aria-labelledby$="-protocol-title"],
  .clip-protocol .arch-section[aria-labelledby$="-stack-title"] {
    display: none !important;
  }
  .clip-protocol .arch-section[aria-labelledby$="-protocol-title"] {
    margin-top: 9px !important;
    padding-top: 10px !important;
  }

  /* ── Layer stack view ───────────────────────────────────────── */
  .clip-compact .arch-stack-layout {
    grid-template-columns: 372px minmax(0, 1fr) !important;
    gap: 14px !important;
  }
  .clip-compact .arch-stack { gap: 8px !important; }
  .clip-compact .arch-layer-btn {
    padding: 11px 12px !important;
    gap: 10px !important;
    border-radius: 13px !important;
  }
  .clip-compact .arch-layer-btn::after { height: 7px !important; }
  .clip-compact .arch-layer-node {
    width: 32px !important;
    height: 32px !important;
    font-size: 10.5px !important;
  }
  .clip-compact .arch-layer-copy { gap: 2px !important; }
  .clip-compact .arch-layer-kicker { font-size: 8px !important; }
  .clip-compact .arch-layer-name {
    font-size: 14px !important;
    line-height: 1.18 !important;
  }
  .clip-compact .arch-layer-metric {
    padding: 5px 7px !important;
    font-size: 10px !important;
  }
  .clip-compact .arch-layer-detail {
    padding: 15px 18px !important;
    border-radius: 16px !important;
  }
  .clip-compact .arch-layer-detail .arch-block:last-child { display: none !important; }
  .clip-compact .arch-detail-topline {
    margin-bottom: 10px !important;
  }
  .clip-compact .arch-detail-index { font-size: 8.8px !important; }
  .clip-compact .arch-cat {
    padding: 3px 7px !important;
    font-size: 8.8px !important;
  }
  .clip-compact .arch-layer-heading {
    gap: 11px !important;
    margin-bottom: 10px !important;
  }
  .clip-compact .arch-layer-badge {
    width: 38px !important;
    height: 38px !important;
    border-radius: 11px !important;
    font-size: 11.5px !important;
  }
  .clip-compact .arch-detail-title { font-size: 22px !important; }
  .clip-compact .arch-detail-sub { margin-top: 4px !important; font-size: 12px !important; }
  .clip-compact .arch-layer-desc {
    margin-bottom: 12px !important;
    font-size: 12.2px !important;
    line-height: 1.56 !important;
  }
  .clip-compact .arch-budget-grid {
    gap: 9px !important;
    margin-bottom: 9px !important;
  }
  .clip-compact .arch-budget-card {
    padding: 9px 11px !important;
    border-radius: 12px !important;
  }
  .clip-compact .arch-budget-label {
    margin-bottom: 5px !important;
    font-size: 8.3px !important;
  }
  .clip-compact .arch-budget-value {
    font-size: 11.4px !important;
    line-height: 1.46 !important;
  }
  .clip-compact .arch-metrics {
    gap: 7px !important;
    margin-bottom: 10px !important;
  }
  .clip-compact .arch-metric {
    padding: 8px 9px !important;
    border-radius: 10px !important;
  }
  .clip-compact .arch-metric dt { font-size: 8px !important; }
  .clip-compact .arch-metric dd { font-size: 10.8px !important; }
  .clip-compact .arch-block { margin-top: 10px !important; }
  .clip-compact .arch-block-head { margin-bottom: 6px !important; }
  .clip-compact .arch-block-head h5 { font-size: 11.5px !important; }
  .clip-compact .arch-block-badge { font-size: 8.4px !important; }
  .clip-compact .arch-path-list { gap: 5px !important; }
  .clip-compact .arch-path-list li { padding: 5px 9px !important; }
  .clip-compact .arch-path-list code { font-size: 10.2px !important; line-height: 1.42 !important; }

  /* ── Protocol explorer view ─────────────────────────────────── */
  .clip-compact .arch-toolbar {
    gap: 8px !important;
    padding: 8px 10px !important;
    margin-bottom: 7px !important;
    border-radius: 14px !important;
  }
  .clip-compact .arch-search-input {
    height: 34px !important;
    font-size: 11px !important;
    border-radius: 10px !important;
  }
  .clip-compact .arch-categories { gap: 5px !important; }
  .clip-compact .arch-chip {
    gap: 5px !important;
    padding: 4px 8px !important;
    font-size: 9.5px !important;
  }
  .clip-compact .arch-chip b {
    min-width: 15px !important;
    height: 15px !important;
    font-size: 8px !important;
  }
  .clip-compact .arch-results-meta {
    margin: 0 0 6px !important;
    font-size: 9.5px !important;
  }
  .clip-compact .arch-protocol-grid {
    grid-template-columns: 330px minmax(0, 1fr) !important;
    gap: 10px !important;
  }
  .clip-compact .arch-command-list {
    gap: 5px !important;
    max-height: 574px !important;
    padding: 7px !important;
    border-radius: 14px !important;
  }
  .clip-compact .arch-command-card {
    gap: 3px !important;
    padding: 6px 8px !important;
    border-radius: 9px !important;
  }
  .clip-compact .arch-command-id { font-size: 10.5px !important; }
  .clip-compact .arch-command-desc {
    font-size: 9.8px !important;
    line-height: 1.35 !important;
    display: -webkit-box !important;
    -webkit-line-clamp: 2 !important;
    -webkit-box-orient: vertical !important;
    overflow: hidden !important;
  }
  .clip-compact .arch-command-card-foot { font-size: 8.5px !important; }
  .clip-compact .arch-command-run-hint { font-size: 8.5px !important; }
  .clip-compact .arch-command-detail {
    padding: 11px 14px !important;
    border-radius: 16px !important;
    max-height: 574px !important;
    overflow: hidden !important;
  }
  .clip-compact .arch-command-head { margin-bottom: 6px !important; }
  .clip-compact .arch-command-title { font-size: 18px !important; }
  .clip-compact .arch-btn {
    padding: 5px 9px !important;
    font-size: 9.5px !important;
  }
  .clip-compact .arch-command-meta { margin-bottom: 6px !important; gap: 5px !important; }
  .clip-compact .arch-meta-chip { font-size: 8.5px !important; padding: 3px 6px !important; }
  .clip-compact .arch-command-long {
    margin-bottom: 8px !important;
    font-size: 10.8px !important;
    line-height: 1.42 !important;
  }
  .clip-compact .arch-code-grid { gap: 8px !important; }
  .clip-compact .arch-code { border-radius: 10px !important; }
  .clip-compact .arch-code-bar { padding: 5px 8px !important; }
  .clip-compact .arch-code-path { font-size: 8.5px !important; }
  .clip-compact .arch-code pre {
    max-height: 146px !important;
    padding: 8px 9px !important;
    font-size: 9px !important;
    line-height: 1.45 !important;
  }
  .clip-compact .arch-result { margin-top: 7px !important; }
  .clip-compact .arch-result-head { padding: 5px 8px !important; }
  .clip-compact .arch-result-title h5 { font-size: 10px !important; }
  .clip-compact .arch-result-body { font-size: 9px !important; }
  .clip-compact .arch-result-placeholder { padding: 8px !important; font-size: 9.5px !important; }
  .clip-compact .arch-run-note { display: none !important; }

  /* Click ripple used by the step script */
  .clip-ripple {
    position: fixed;
    z-index: 99999;
    pointer-events: none;
    border-radius: 50%;
    border: 2px solid #ff2e58;
    box-shadow: 0 0 18px rgba(255, 46, 88, 0.85), inset 0 0 12px rgba(56, 189, 248, 0.6);
    transform: translate(-50%, -50%);
    animation: clipRipple 520ms cubic-bezier(0.16, 0.84, 0.28, 1) forwards;
  }
  @keyframes clipRipple {
    0% { width: 8px; height: 8px; opacity: 1; }
    100% { width: 74px; height: 74px; opacity: 0; }
  }
`;

const setupScript = `
  const host = document.getElementById('studio-stage');
  if (!host) throw new Error('Missing #studio-stage');
  const style = document.createElement('style');
  style.id = 'arch-clip-cinema-style';
  style.textContent = ${JSON.stringify(CINEMA_CSS)};
  document.head.appendChild(style);
  const root = host.querySelector('.arch-explorer');
  if (!root) throw new Error('Architecture explorer did not mount');
  root.classList.add('clip-compact', 'clip-layers');
  window.__archClipState = { mode: 'layers', lastLayer: 'aura-optics-x1s', filter: 'all' };
`;

const stepScript = `
  (t, frame, total) => {
    const host = document.getElementById('studio-stage');
    const root = host && host.querySelector('.arch-explorer');
    if (!root) return;
    const state = window.__archClipState || (window.__archClipState = {});

    const rippleAt = (el) => {
      if (!el) return;
      const rect = el.getBoundingClientRect();
      const dot = document.createElement('span');
      dot.className = 'clip-ripple';
      dot.style.left = (rect.left + Math.min(rect.width * 0.5, 180)) + 'px';
      dot.style.top = (rect.top + rect.height / 2) + 'px';
      document.body.appendChild(dot);
      setTimeout(() => dot.remove(), 620);
    };

    const clickLayer = (layerId) => {
      const btn = root.querySelector('[data-layer-id="' + layerId + '"]');
      if (!btn) return;
      rippleAt(btn);
      btn.click();
      state.lastLayer = layerId;
    };

    const clickChip = (categoryId) => {
      const chip = root.querySelector('[data-category="' + categoryId + '"]');
      if (!chip) return;
      rippleAt(chip);
      chip.click();
      state.filter = categoryId;
    };

    if (frame === 0) {
      root.classList.add('clip-layers');
      root.classList.remove('clip-protocol');
    }

    // Frame 5 → Snapdragon Reality Elite compute puck
    if (frame === 5) {
      clickLayer('reality-elite-puck');
    }

    // Frame 14 → Local NeuTTS Mini 1 JNI speech engine
    if (frame === 14) {
      clickLayer('neutts-mini-1-jni');
    }

    // Frame 23 → Blood XR 0.0.22 Engine
    if (frame === 23) {
      clickLayer('blood-xr-engine');
    }

    // Frame 31 → reveal the 24-command protocol explorer
    if (frame === 31) {
      root.classList.remove('clip-layers');
      root.classList.add('clip-protocol');
      const list = root.querySelector('[data-arch-command-list]');
      if (list) list.scrollTop = 0;
    }

    // Frame 32 → filter protocol commands by Hardware
    if (frame === 32) {
      clickChip('hardware');
    }

    // Keep the first protocol card selected in view during the Hardware filter
    if (frame === 33) {
      const active = root.querySelector('.arch-command-card.is-active');
      if (active && active.scrollIntoView) active.scrollIntoView({ block: 'nearest' });
    }
  }
`;

export default {
  id: '10-architecture-6layer',
  title: '6-Layer XREAL Aura Stack & Protocol Explorer',
  category: 'Developer',
  summary: 'Interactive hardware-to-software architecture from Snapdragon Reality Elite to Blood XR & NeuTTS.',
  path: '/__studio.html?title=Architecture+Explorer',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 18,
  mountLab: {
    modulePath: './js/architecture-explorer.js',
    exportName: 'mountArchitectureExplorer',
    options: {},
  },
  setupScript,
  stepScript,
};
