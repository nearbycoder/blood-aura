// Video capture spec 48 — LAN Co-Presence, 3D Voice & CRDT Room.
// Mounts the Wave 15 Co-Presence Room Lab into the studio stage, compacts its
// cards into a 3-column 1280x720 layout, sweeps listener yaw so the Bose L/R
// spatializer meters track the selected peer, replays out-of-order CRDT
// whiteboard packets, and demonstrates deterministic host failover.

export default {
  id: '48-lab-copresence-room',
  title: 'LAN Co-Presence, 3D Voice & CRDT Room',
  category: 'Spatial OS',
  summary: 'Multi-headset 60Hz spatial room radar, Bose L/R voice spatializer, CRDT stroke convergence, and host failover.',
  path: '/__studio.html?title=LAN+Co-Presence+Room',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 700,
  posterFrameIndex: 38,
  mountLab: {
    modulePath: './js/copresence-room-lab.js',
    exportName: 'mountCopresenceRoomLab',
    options: {},
  },
  setupScript: `
    // Fit radar, spatializer, fleet sync, and CRDT whiteboard into 1280x720.
    const styleId = 'clip-fit-48-lab-copresence-room';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1280px !important; height: 720px !important; margin: 0 !important; padding: 0 !important; }
        .cop-root {
          width: 1280px !important;
          height: 720px !important;
          margin: 0 !important;
          padding: 13px 18px 14px !important;
          border-radius: 0 !important;
          box-sizing: border-box !important;
          display: flex !important;
          flex-direction: column !important;
          overflow: hidden !important;
        }
        .cop-hero {
          margin-bottom: 10px !important;
          align-items: center !important;
          flex-wrap: nowrap !important;
          gap: 14px !important;
        }
        .cop-eyebrow { margin-bottom: 3px !important; font-size: 9.5px !important; }
        .cop-title { font-size: 26px !important; }
        .cop-subtitle {
          margin-top: 3px !important;
          font-size: 11.5px !important;
          line-height: 1.38 !important;
          max-width: 840px !important;
        }
        .cop-hero-badges { flex-wrap: nowrap !important; gap: 6px !important; }
        .cop-hero-badge { padding: 5px 10px !important; font-size: 10.5px !important; white-space: nowrap !important; }
        .cop-layout {
          flex: 1 1 auto !important;
          min-height: 0 !important;
          display: grid !important;
          grid-template-columns: 1.1fr 1fr 1fr !important;
          gap: 11px !important;
          align-items: stretch !important;
        }
        .cop-layout > .cop-radar-card { grid-column: 1 !important; min-height: 0 !important; }
        .cop-layout > .cop-side {
          grid-column: 2 !important;
          gap: 10px !important;
          min-height: 0 !important;
          grid-template-rows: auto 1fr !important;
        }
        .cop-layout > .cop-crdt-card { grid-column: 3 !important; min-height: 0 !important; }
        .cop-card { padding: 11px 12px !important; border-radius: 14px !important; }
        .cop-card-head { margin-bottom: 8px !important; gap: 8px !important; align-items: center !important; }
        .cop-card-head h3 { font-size: 13.5px !important; margin-top: 2px !important; }
        .cop-kicker { font-size: 8.5px !important; letter-spacing: 0.13em !important; }
        .cop-chip { font-size: 9.5px !important; padding: 3px 7px !important; }
        .cop-note { margin-top: 7px !important; font-size: 9.5px !important; line-height: 1.38 !important; }
        .cop-note code { font-size: 9px !important; }
        .cop-btn { padding: 6px 9px !important; font-size: 10px !important; border-radius: 8px !important; }

        .cop-radar-wrap { border-radius: 12px !important; }
        .cop-peer-chips { gap: 5px !important; margin-top: 8px !important; }
        .cop-peer-chip { padding: 4px 8px !important; font-size: 10px !important; gap: 5px !important; }
        .cop-chip-dot { width: 7px !important; height: 7px !important; }

        .cop-meter-grid { gap: 6px !important; }
        .cop-meter-row { grid-template-columns: 14px minmax(0, 1fr) 34px !important; gap: 6px !important; }
        .cop-meter-tag { font-size: 9px !important; }
        .cop-meter-track { height: 8px !important; }
        .cop-meter-value { font-size: 10px !important; }
        .cop-balance { margin: 9px 0 2px !important; }
        .cop-balance-label { font-size: 9px !important; }
        .cop-spatial-stats { gap: 5px !important; margin-top: 8px !important; }
        .cop-spatial-stats > div { padding: 5px 6px !important; border-radius: 8px !important; }
        .cop-spatial-stats strong { font-size: 10px !important; }
        .cop-stat-label { font-size: 7.5px !important; letter-spacing: 0.1em !important; margin-bottom: 2px !important; }
        .cop-yaw-control { margin-top: 9px !important; font-size: 10px !important; }
        .cop-yaw-control input[type="range"] { margin-top: 2px !important; height: 16px !important; }

        .cop-pin { padding: 4px 8px !important; border-radius: 8px !important; gap: 5px !important; }
        .cop-pin-digits { font-size: 13px !important; }
        .cop-fleet-list { gap: 4px !important; }
        .cop-fleet-row { padding: 5px 7px !important; font-size: 10.5px !important; gap: 6px !important; border-radius: 8px !important; }
        .cop-fleet-name em { font-size: 8.5px !important; }
        .cop-fleet-device { font-size: 9.5px !important; }
        .cop-fleet-status { font-size: 8.5px !important; }
        .cop-fleet-footer { margin-top: 9px !important; gap: 8px !important; }
        .cop-host-readout strong { font-size: 12px !important; }
        .cop-migration-log { font-size: 9.5px !important; }

        .cop-board-wrap { border-radius: 12px !important; }
        .cop-crdt-meta { gap: 9px !important; margin-top: 7px !important; font-size: 10px !important; }
        .cop-crdt-actions { gap: 6px !important; margin-top: 8px !important; }
        .cop-delivery-log { margin-top: 8px !important; font-size: 10px !important; gap: 6px !important; }
        .cop-delivery-log code {
          font-size: 9.5px !important;
          padding: 2px 5px !important;
          white-space: normal !important;
          overflow-wrap: anywhere !important;
        }
        .cop-log-label { font-size: 8.5px !important; }
        .cop-convergence-row { margin-top: 7px !important; }
        .cop-ok, .cop-pending { font-size: 10.5px !important; }
      \`;
      document.head.appendChild(style);
    }
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `(t, frame) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;

    const click = (selector) => {
      const el = stage.querySelector(selector);
      if (el && typeof el.click === 'function') el.click();
    };

    const setYaw = (deg) => {
      const input = stage.querySelector('[data-cop-yaw]');
      if (!input) return;
      input.value = String(deg);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    };

    // Frames 2–22 — sweep the listener yaw from -90° to +90°.
    if (frame >= 2 && frame <= 22) {
      const progress = (frame - 2) / 20;
      setYaw(Math.round(-90 + progress * 180));
    }

    // Frame 8 — switch the selected talker to host Nova mid-sweep.
    if (frame === 8) click('[data-cop-select="peer-nova"]');

    // Frame 24 — out-of-order CRDT packet replay #1 (proves convergence).
    if (frame === 24) click('[data-cop-action="reorder"]');

    // Frame 28 — add a fresh local stroke, resetting convergence proof.
    if (frame === 28) click('[data-cop-action="add-local"]');

    // Frame 31 — replay again with a rotated delivery order.
    if (frame === 31) click('[data-cop-action="reorder"]');

    // Frame 35 — drop host Nova and fail over to earliest-joined peer Kite.
    if (frame === 35) click('[data-cop-action="migrate"]');
  }`,
};
