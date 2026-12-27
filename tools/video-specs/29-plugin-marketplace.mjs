// Video capture spec 29 — OpenAI Voice Tool & Spatial Plugin Marketplace.
// Mounts js/plugin-marketplace.js and walks the live catalog: filters to Media
// plugins (frame 5), selects the Plex / Jellyfin card (frame 15), flips the
// inspector to the exported OpenAI Responses API tool schema (frame 25), then
// runs a dry-run voice trigger and reveals the generated function_call (frame 34).

const MARKETPLACE_CSS = `
  html, body {
    margin: 0 !important;
    padding: 0 !important;
    overflow: hidden !important;
    background: radial-gradient(circle at 20% 0%, rgba(220,38,38,0.14), transparent 45%),
                radial-gradient(circle at 85% 15%, rgba(56,189,248,0.12), transparent 45%),
                #05070d !important;
  }
  #studio-stage {
    width: 1280px !important;
    height: 720px !important;
    margin: 0 !important;
    padding: 0 !important;
  }
  .pm-shell {
    width: 1280px !important;
    height: 720px !important;
    padding: 12px 18px 14px !important;
    border: 0 !important;
    border-radius: 0 !important;
    overflow: hidden !important;
    display: flex !important;
    flex-direction: column !important;
    box-shadow: none !important;
  }
  .pm-shell *,
  .pm-shell *::before,
  .pm-shell *::after {
    transition: none !important;
  }

  /* Header */
  .pm-shell .pm-header {
    flex: 0 0 auto;
    align-items: center !important;
    gap: 14px !important;
    flex-wrap: nowrap !important;
  }
  .pm-shell .pm-header-copy {
    max-width: 860px !important;
    gap: 3px !important;
  }
  .pm-shell .pm-eyebrow {
    font-size: 8.5px !important;
    letter-spacing: 0.15em !important;
  }
  .pm-shell h2 {
    font-size: 21px !important;
    line-height: 1.08 !important;
    letter-spacing: -0.02em !important;
  }
  .pm-shell .pm-lede {
    font-size: 10.5px !important;
    line-height: 1.35 !important;
    max-width: 92ch !important;
    display: -webkit-box !important;
    -webkit-line-clamp: 1;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .pm-shell .pm-stats {
    gap: 6px !important;
    flex-wrap: nowrap !important;
    flex: 0 0 auto;
  }
  .pm-shell .pm-stats > div {
    min-width: 72px !important;
    padding: 6px 10px !important;
    border-radius: 10px !important;
  }
  .pm-shell .pm-stats dt {
    font-size: 7.5px !important;
    letter-spacing: 0.1em !important;
  }
  .pm-shell .pm-stats dd {
    font-size: 14px !important;
    margin-top: 0 !important;
  }

  /* Tabs */
  .pm-shell .pm-tabs {
    flex: 0 0 auto;
    margin: 8px 0 6px !important;
    padding: 3px !important;
    gap: 4px !important;
    border-radius: 10px !important;
  }
  .pm-shell .pm-tab {
    padding: 5px 11px !important;
    font-size: 10px !important;
    border-radius: 8px !important;
  }

  /* Catalog panel */
  .pm-shell .pm-panel[data-pm-panel="catalog"] {
    flex: 1 1 auto !important;
    min-height: 0 !important;
    display: flex !important;
    flex-direction: column !important;
  }
  .pm-shell .pm-toolbar {
    flex: 0 0 auto;
    grid-template-columns: minmax(0, 1fr) 190px !important;
    gap: 8px !important;
  }
  .pm-shell .pm-search > span,
  .pm-shell .pm-risk-filter > span {
    display: none !important;
  }
  .pm-shell .pm-input,
  .pm-shell .pm-select {
    padding: 6px 9px !important;
    font-size: 10.5px !important;
    border-radius: 8px !important;
  }
  .pm-shell .pm-categories {
    flex: 0 0 auto;
    margin: 7px 0 4px !important;
    gap: 5px !important;
  }
  .pm-shell .pm-pill {
    padding: 4px 8px !important;
    font-size: 9.5px !important;
    border-radius: 8px !important;
  }
  .pm-shell .pm-pill span {
    min-width: 15px !important;
    font-size: 8px !important;
    padding: 0 4px !important;
  }
  .pm-shell .pm-results-count {
    flex: 0 0 auto;
    margin-bottom: 5px !important;
    font-size: 9px !important;
  }

  /* Card grid + inspector split */
  .pm-shell .pm-layout {
    flex: 1 1 auto !important;
    min-height: 0 !important;
    grid-template-columns: minmax(0, 0.86fr) minmax(0, 1.14fr) !important;
    gap: 10px !important;
    align-items: stretch !important;
  }
  .pm-shell .pm-grid {
    gap: 8px !important;
    align-content: start !important;
    overflow: hidden !important;
    min-height: 0 !important;
  }
  .pm-shell .pm-card {
    gap: 6px !important;
    padding: 10px 12px 9px !important;
    border-radius: 14px !important;
  }
  .pm-shell .pm-card h3 {
    font-size: 13px !important;
    line-height: 1.2 !important;
  }
  .pm-shell .pm-card-cat {
    font-size: 7.5px !important;
    margin-bottom: 2px !important;
  }
  .pm-shell .pm-card-author {
    font-size: 8.5px !important;
    margin-top: 2px !important;
  }
  .pm-shell .pm-card-summary {
    font-size: 10px !important;
    line-height: 1.38 !important;
    display: -webkit-box !important;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .pm-shell .pm-card-voice {
    font-size: 9px !important;
    line-height: 1.35 !important;
    white-space: nowrap !important;
    overflow: hidden !important;
    text-overflow: ellipsis !important;
    padding-left: 7px !important;
  }
  .pm-shell .pm-card-foot {
    font-size: 8.5px !important;
    padding-top: 5px !important;
  }
  .pm-shell .pm-badges {
    gap: 4px !important;
  }
  .pm-shell .pm-perm {
    font-size: 7.5px !important;
    padding: 1px 5px !important;
  }
  .pm-shell .pm-risk {
    font-size: 7.5px !important;
    padding: 2px 6px !important;
  }

  /* Inspector */
  .pm-shell .pm-inspector {
    position: static !important;
    height: 100% !important;
    min-height: 0 !important;
    max-height: none !important;
    overflow-y: auto !important;
    padding: 11px 12px !important;
    border-radius: 14px !important;
    scrollbar-width: thin;
  }
  .pm-shell .pm-inspector-inner {
    gap: 7px !important;
  }
  .pm-shell .pm-inspector-head h3 {
    font-size: 15px !important;
    line-height: 1.18 !important;
  }
  .pm-shell .pm-inspector-head .pm-eyebrow {
    font-size: 7.5px !important;
  }
  .pm-shell .pm-inspector-head .pm-card-author {
    font-size: 8.5px !important;
  }
  .pm-shell .pm-icon-btn {
    width: 22px !important;
    height: 22px !important;
    font-size: 12px !important;
  }
  .pm-shell .pm-inspector-summary {
    font-size: 10px !important;
    line-height: 1.35 !important;
    display: -webkit-box !important;
    -webkit-line-clamp: 1;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .pm-shell .pm-inspector-badges {
    gap: 6px !important;
  }
  .pm-shell .pm-inspector-badges code {
    font-size: 8px !important;
    padding: 2px 5px !important;
  }
  .pm-shell .pm-inspector-perms {
    gap: 4px !important;
  }
  .pm-shell .pm-gate-note {
    display: none !important;
  }
  .pm-shell .pm-inspector-tabs {
    gap: 4px !important;
    padding-bottom: 5px !important;
  }
  .pm-shell .pm-insp-tab {
    padding: 4px 8px !important;
    font-size: 9px !important;
    border-radius: 7px !important;
  }
  .pm-shell .pm-code {
    padding: 7px 9px !important;
    border-radius: 8px !important;
    max-height: 180px !important;
    font-size: 8.5px !important;
    line-height: 1.38 !important;
    scrollbar-width: thin;
  }
  .pm-shell .pm-inspector-code {
    display: grid !important;
    gap: 5px !important;
  }
  .pm-shell .pm-inspector-code .pm-hint {
    display: none !important;
  }
  .pm-shell .pm-voice-sim {
    padding-top: 8px !important;
    gap: 5px !important;
  }
  .pm-shell .pm-section-title {
    margin-bottom: 2px !important;
    font-size: 8.5px !important;
  }
  .pm-shell .pm-voice-sim > .pm-hint {
    display: none !important;
  }
  .pm-shell .pm-sim-form .pm-input {
    padding: 5px 8px !important;
    font-size: 9.5px !important;
  }
  .pm-shell .pm-primary-btn {
    padding: 6px 10px !important;
    font-size: 9.5px !important;
    border-radius: 8px !important;
  }
  .pm-shell .pm-example-chips {
    gap: 4px !important;
  }
  .pm-shell .pm-example-chip {
    padding: 3px 6px !important;
    font-size: 8.5px !important;
    border-radius: 7px !important;
  }
  .pm-shell .pm-sim-empty {
    padding: 7px 9px !important;
    font-size: 9px !important;
  }
  .pm-shell .pm-sim-result {
    padding: 8px 9px !important;
    gap: 5px !important;
    border-radius: 10px !important;
  }
  .pm-shell .pm-sim-head {
    gap: 5px !important;
  }
  .pm-shell .pm-sim-head strong {
    font-size: 11px !important;
  }
  .pm-shell .pm-sim-badge {
    font-size: 7px !important;
    padding: 1px 5px !important;
  }
  .pm-shell .pm-sim-summary {
    font-size: 9px !important;
    line-height: 1.35 !important;
  }
  .pm-shell .pm-sim-flags {
    gap: 4px !important;
  }
  .pm-shell .pm-flag {
    font-size: 7.5px !important;
    padding: 1px 5px !important;
  }
  .pm-shell .pm-sim-phrase {
    font-size: 8.5px !important;
  }
  .pm-shell .pm-code-label {
    font-size: 7px !important;
  }
  .pm-shell .pm-sim-result .pm-code {
    max-height: 108px !important;
    font-size: 8px !important;
  }
  .pm-shell .pm-details,
  .pm-shell .pm-install {
    display: none !important;
  }

  /* Final dry-run beat: tighten inspector so result fits above the fold */
  .pm-shell.clip-simulated .pm-inspector-summary,
  .pm-shell.clip-simulated .pm-inspector-perms,
  .pm-shell.clip-simulated .pm-example-chips {
    display: none !important;
  }
  .pm-shell.clip-simulated .pm-inspector-code .pm-code {
    max-height: 75px !important;
  }

  /* Click ripple */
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
    100% { width: 70px; height: 70px; opacity: 0; }
  }
`;

const setupScript = `
  const host = document.getElementById('studio-stage');
  if (!host) throw new Error('Missing #studio-stage');
  const root = host.querySelector('.pm-shell');
  if (!root) throw new Error('Plugin marketplace did not mount');
  const style = document.createElement('style');
  style.id = 'clip-29-marketplace-style';
  style.textContent = ${JSON.stringify(MARKETPLACE_CSS)};
  document.head.appendChild(style);
  window.scrollTo(0, 0);
  window.__pmClipState = { category: 'all', selected: 'home_assistant_matter_bridge' };
`;

const stepScript = `
  (t, frame, total) => {
    const host = document.getElementById('studio-stage');
    const root = host && host.querySelector('.pm-shell');
    if (!root) return;
    const state = window.__pmClipState || (window.__pmClipState = {});

    const rippleAt = (el) => {
      if (!el) return;
      const rect = el.getBoundingClientRect();
      const dot = document.createElement('span');
      dot.className = 'clip-ripple';
      dot.style.left = (rect.left + rect.width * 0.5) + 'px';
      dot.style.top = (rect.top + rect.height * 0.5) + 'px';
      document.body.appendChild(dot);
      setTimeout(() => dot.remove(), 620);
    };

    const clickEl = (el) => {
      if (!el || typeof el.click !== 'function') return false;
      rippleAt(el);
      el.click();
      return true;
    };

    // Frame 5 — filter plugin categories to Media
    if (frame === 5) {
      const pill = root.querySelector('[data-pm-action="set-category"][data-pm-category="Media"]');
      if (clickEl(pill)) state.category = 'Media';
    }

    // Frame 15 — select the Plex / Jellyfin Cinema Pilot plugin card
    if (frame === 15) {
      const card = root.querySelector('[data-pm-plugin="plex_jellyfin_cinema_pilot"]');
      if (clickEl(card)) state.selected = 'plex_jellyfin_cinema_pilot';
    }

    // Frame 25 — inspect its exported OpenAI Responses API tool schema
    if (frame === 25) {
      const tab = root.querySelector('[data-pm-inspector-tab="openai"]');
      clickEl(tab);
      const inspector = root.querySelector('.pm-inspector');
      if (inspector) inspector.scrollTop = 0;
    }

    // Frame 34 — run a dry-run voice trigger and reveal the function_call JSON
    if (frame === 34) {
      const chip = root.querySelector('[data-pm-action="use-voice-example"]');
      let triggered = clickEl(chip);
      if (!triggered) {
        const input = root.querySelector('[data-pm-input="voice-phrase"]');
        if (input) input.value = 'play the next episode of Severance on Plex';
        triggered = clickEl(root.querySelector('[data-pm-action="simulate-voice"]'));
      }
      if (triggered) {
        root.classList.add('clip-simulated');
        const inspector = root.querySelector('.pm-inspector');
        if (inspector) inspector.scrollTop = inspector.scrollHeight;
      }
    }
  }
`;

export default {
  id: '29-plugin-marketplace',
  title: 'Custom OpenAI Voice Plugin Marketplace & Schema Lab',
  category: 'Voice & AI',
  summary: '10 MIT community voice tool plugins with sandboxed JSON Schema validation and dry-run triggers.',
  path: '/__studio.html?title=Plugin+Marketplace',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 36,
  mountLab: {
    modulePath: './js/plugin-marketplace.js',
    exportName: 'mountPluginMarketplace',
    options: {},
  },
  setupScript,
  stepScript,
};
