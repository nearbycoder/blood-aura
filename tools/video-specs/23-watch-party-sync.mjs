// Video capture spec 23 — Watch Party Sync & 4-Box Sports Multiview.
// Mounts the interactive watch-party demo (4 XREAL Aura viewers synced to one
// match clock) and steps through reaction bursts, auto-sync nudges, and
// click-to-solo sports multiview audio swaps inside #studio-stage.

export default {
  id: '23-watch-party-sync',
  title: 'Watch Party Sync & 4-Box Sports Multiview',
  category: 'Cinema & Audio',
  summary: 'Sub-25ms 4-peer playback convergence, spatial emoji reactions, and click-to-solo sports feeds.',
  path: '/__studio.html?title=Watch+Party+Sync',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 34,
  mountLab: {
    modulePath: './js/watch-party-demo.js',
    exportName: 'mountWatchPartyDemo',
    options: {},
  },
  setupScript: `
    // Fit the full 4-viewer watch party + 4-box sports multiview into the 1280x720 frame.
    const styleId = 'clip-fit-23-watch-party-sync';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1280px !important; margin: 0 !important; padding: 0 !important; }
        .wp-demo {
          margin: 0 !important;
          height: 720px !important;
          padding: 12px 16px 14px !important;
          border-radius: 0 !important;
          display: flex !important;
          flex-direction: column !important;
        }
        .wp-head { flex-wrap: nowrap !important; align-items: flex-start !important; gap: 14px !important; }
        .wp-title { font-size: 27px !important; margin: 3px 0 4px !important; }
        .wp-sub { font-size: 12px !important; line-height: 1.42 !important; }
        .wp-head-actions { gap: 7px !important; flex-wrap: nowrap !important; }
        .wp-clock { padding: 5px 10px !important; font-size: 11px !important; }
        .wp-toggle, .wp-btn { min-height: 30px !important; padding: 5px 11px !important; font-size: 11.5px !important; }
        .wp-summary { margin: 9px 0 8px !important; font-size: 10.5px !important; }
        .wp-stage { flex: 1 1 auto !important; display: flex !important; flex-direction: column !important; justify-content: center !important; min-height: 0 !important; }
        .wp-viewers { gap: 11px !important; }
        .wp-viewer { padding: 12px !important; gap: 8px !important; border-radius: 16px !important; }
        .wp-avatar { width: 28px !important; height: 28px !important; font-size: 12px !important; }
        .wp-viewer-top { gap: 7px !important; }
        .wp-viewer-id strong { font-size: 13px !important; }
        .wp-seat { font-size: 9.5px !important; }
        .wp-sync-badge { font-size: 8px !important; padding: 3px 6px !important; }
        .wp-drift-row { font-size: 10.5px !important; }
        .wp-drift-row b { font-size: 12px !important; }
        .wp-drift-track { height: 7px !important; margin-top: 4px !important; }
        .wp-drift-scale { font-size: 7.5px !important; margin-top: 2px !important; }
        .wp-rate-row { font-size: 10.5px !important; }
        .wp-rate-row b { font-size: 14px !important; }
        .wp-pills { gap: 3px !important; }
        .wp-pill { font-size: 8.5px !important; padding: 5px 1px !important; border-radius: 6px !important; }
        .wp-reacts { gap: 5px !important; padding-top: 1px !important; }
        .wp-reacts-label { font-size: 8.5px !important; }
        .wp-react-btn { width: 25px !important; height: 25px !important; font-size: 13px !important; }
        .wp-burst-emoji { font-size: 32px !important; }
        .wp-multiview { margin-top: 8px !important; padding-top: 10px !important; }
        .wp-mv-head { margin-bottom: 8px !important; align-items: center !important; }
        .wp-mv-title { font-size: 17px !important; margin: 2px 0 0 !important; }
        .wp-mv-status { font-size: 10.5px !important; }
        .wp-mv-grid { grid-template-columns: repeat(4, minmax(0, 1fr)) !important; gap: 10px !important; }
        .wp-feed { padding: 10px !important; gap: 5px !important; border-radius: 14px !important; }
        .wp-feed-channel { font-size: 8.5px !important; }
        .wp-feed-tag { font-size: 7.5px !important; padding: 2px 6px !important; }
        .wp-feed-art { gap: 8px !important; }
        .wp-feed-icon { width: 32px !important; height: 32px !important; font-size: 17px !important; border-radius: 9px !important; }
        .wp-feed-league { font-size: 8px !important; }
        .wp-feed-score { font-size: 21px !important; }
        .wp-feed-matchup { font-size: 10.5px !important; }
        .wp-feed-clock { font-size: 9px !important; }
        .wp-feed-wave { height: 11px !important; }
        .wp-feed-level { font-size: 8.5px !important; }
        .wp-feed-commentary { font-size: 9px !important; padding-top: 4px !important; }
      \`;
      document.head.appendChild(style);
    }
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `async (t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;
    const clickInStage = (selector) => {
      const el = stage.querySelector(selector);
      if (el && typeof el.click === 'function') el.click();
    };

    // Frame 5 — Spatial emoji reactions burst across the four viewer cards.
    if (frame === 5) {
      clickInStage('[data-wp-action="react"][data-wp-viewer="maya"][data-wp-emoji="🔥"]');
      clickInStage('[data-wp-action="react"][data-wp-viewer="dev"][data-wp-emoji="👏"]');
      clickInStage('[data-wp-action="react"][data-wp-viewer="rin"][data-wp-emoji="😱"]');
    }

    // Frame 14 — Drop to manual control and fire explicit nudge-all sync nudges.
    if (frame === 14) {
      clickInStage('[data-wp-action="toggle-sync"]');
      clickInStage('[data-wp-action="nudge-all"]');
    }

    // Frame 23 — Click the basketball box to solo its audio in the 4-box multiview.
    if (frame === 23) {
      clickInStage('[data-wp-action="solo-audio"][data-wp-feed="basketball"]');
    }

    // Frame 32 — Solo motorsport audio, re-enable auto-sync nudges, and burst reactions.
    if (frame === 32) {
      clickInStage('[data-wp-action="solo-audio"][data-wp-feed="motorsport"]');
      clickInStage('[data-wp-action="toggle-sync"]');
      clickInStage('[data-wp-action="react"][data-wp-viewer="maya"][data-wp-emoji="🎉"]');
      clickInStage('[data-wp-action="react"][data-wp-viewer="rin"][data-wp-emoji="💯"]');
      clickInStage('[data-wp-action="react"][data-wp-viewer="dev"][data-wp-emoji="🙌"]');
    }
  }`,
};
