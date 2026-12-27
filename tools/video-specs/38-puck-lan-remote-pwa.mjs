// Video capture spec 38 — Compute Puck LAN Companion Remote PWA
// Mounts site/js/puck-companion-web.js (mountPuckCompanionWeb) in Demo Loopback
// Mode, glides across the capacitive touchpad canvas, sweeps the electrochromic
// dimmer + Bose open-ear volume, beams a URL, and taps spatial mode pills while
// the live wire-protocol inspector streams canonical JSON envelopes.

export default {
  id: '38-puck-lan-remote-pwa',
  title: 'Compute Puck LAN Companion Remote PWA',
  category: 'Travel & Smart Home',
  summary: '6-digit PIN + HMAC-SHA256 phone touchpad, dimming/Bose volume controls, and URL beaming.',
  path: '/__studio.html?title=Compute+Puck+LAN+Remote',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 700,
  posterFrameIndex: 18,
  mountLab: {
    modulePath: './js/puck-companion-web.js',
    exportName: 'mountPuckCompanionWeb',
    options: {},
  },
  setupScript: `
    const controller = window.__studioController;
    const stage = document.getElementById('studio-stage');
    if (!stage) return;
    const root = stage.querySelector('[data-pcw-root]');
    const puck = stage.querySelector('.pcw-puck');
    if (!root || !puck) return;

    // Two-column cockpit layout so the whole remote fits cleanly in 1280x720.
    const pair = puck.querySelector('.pcw-pair');
    const padWrap = puck.querySelector('.pcw-pad-wrap');
    const sections = Array.from(puck.querySelectorAll(':scope > .pcw-section'));
    const grid = puck.querySelector('.pcw-grid');
    const inspector = puck.querySelector('.pcw-inspector');
    if (!puck.querySelector('.pcw-col-left')) {
      const left = document.createElement('div');
      left.className = 'pcw-col pcw-col-left';
      const right = document.createElement('div');
      right.className = 'pcw-col pcw-col-right';
      [pair, padWrap, ...sections].forEach((node) => node && left.appendChild(node));
      [grid, inspector].forEach((node) => node && right.appendChild(node));
      puck.appendChild(left);
      puck.appendChild(right);
    }

    const styleId = 'clip-fit-38-puck-lan-remote-pwa';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; margin: 0 !important; overflow: hidden !important; }
        #studio-stage { width: 1280px !important; margin: 0 !important; padding: 0 !important; }
        .pcw-demo {
          width: 1280px !important;
          max-width: none !important;
          height: 720px !important;
          margin: 0 !important;
          padding: 10px 12px !important;
          border-radius: 0 !important;
          background:
            radial-gradient(900px 480px at 35% -10%, rgba(255, 46, 85, 0.18), transparent 62%),
            radial-gradient(760px 460px at 100% 110%, rgba(56, 189, 248, 0.12), transparent 64%),
            #05060b !important;
          overflow: hidden !important;
        }
        .pcw-puck {
          height: 700px !important;
          padding: 12px 14px !important;
          gap: 10px !important;
          border-radius: 20px !important;
          grid-template-columns: minmax(0, 1.04fr) minmax(0, 0.96fr) !important;
          grid-template-rows: auto minmax(0, 1fr) auto !important;
          align-items: start !important;
        }
        .pcw-head { grid-column: 1 / -1; grid-row: 1; }
        .pcw-foot { grid-column: 1 / -1; grid-row: 3; font-size: 9px !important; }
        .pcw-col-left, .pcw-col-right {
          display: grid !important;
          gap: 9px !important;
          align-content: start !important;
          min-height: 0 !important;
          min-width: 0 !important;
        }
        .pcw-col-left { grid-column: 1; grid-row: 2; }
        .pcw-col-right { grid-column: 2; grid-row: 2; }

        .pcw-col-left .pcw-pair { padding: 8px 10px !important; gap: 6px !important; border-radius: 14px !important; }
        .pcw-col-left .pcw-pair-grid { gap: 7px !important; }
        .pcw-col-left .pcw-field > span { font-size: 9px !important; }
        .pcw-demo input[type="text"], .pcw-demo input[type="url"] {
          min-height: 34px !important;
          padding: 6px 9px !important;
          font-size: 12px !important;
          border-radius: 10px !important;
        }
        .pcw-btn { min-height: 34px !important; padding: 6px 10px !important; font-size: 12px !important; border-radius: 10px !important; }
        .pcw-col-left .pcw-pair-actions { gap: 6px !important; }
        .pcw-col-left .pcw-notice { font-size: 10.5px !important; line-height: 1.35 !important; min-height: 0 !important; }
        .pcw-col-left .pcw-pad-wrap { padding: 9px 10px !important; gap: 6px !important; border-radius: 14px !important; }
        .pcw-col-left .pcw-pad-head { font-size: 11px !important; }
        .pcw-col-left .pcw-pad { height: 242px !important; border-radius: 13px !important; }
        .pcw-col-left .pcw-pad-meta { font-size: 9px !important; }
        .pcw-col-left .pcw-section { gap: 5px !important; }
        .pcw-col-left .pcw-pill { min-height: 32px !important; padding: 5px 9px !important; font-size: 11px !important; }
        .pcw-col-left .pcw-modes { grid-template-columns: repeat(5, minmax(0, 1fr)) !important; gap: 5px !important; }
        .pcw-col-left .pcw-mode { min-height: 52px !important; padding: 6px 6px !important; gap: 4px !important; border-radius: 11px !important; }
        .pcw-col-left .pcw-mode-glyph { font-size: 14px !important; }
        .pcw-col-left .pcw-mode-copy strong { font-size: 9.5px !important; letter-spacing: -0.02em !important; }
        .pcw-col-left .pcw-mode-copy small { font-size: 7.5px !important; }

        .pcw-col-right .pcw-grid { gap: 7px !important; }
        .pcw-col-right .pcw-card { padding: 8px 10px !important; gap: 6px !important; border-radius: 13px !important; }
        .pcw-card h3, .pcw-section h3, .pcw-inspector h3 { font-size: 10px !important; letter-spacing: 0.1em !important; }
        .pcw-col-right .pcw-row { gap: 6px !important; }
        .pcw-col-right .pcw-card-inputs .pcw-row input { min-height: 32px !important; }
        .pcw-col-right .pcw-card-inputs .pcw-row .pcw-btn { min-height: 32px !important; }
        .pcw-col-right .pcw-card-voice { grid-column: 1 / -1 !important; }
        .pcw-col-right .pcw-orb { min-height: 46px !important; padding: 7px 12px !important; }
        .pcw-col-right .pcw-orb-core { width: 22px !important; height: 22px !important; }
        .pcw-col-right input[type="range"] { height: 20px !important; }
        .pcw-col-right .pcw-card output { font-size: 12px !important; }

        .pcw-col-right .pcw-inspector {
          grid-template-columns: minmax(0, 1fr) minmax(0, 1.05fr) !important;
          grid-template-areas: "ihead ihead" "ijson ilist" !important;
          column-gap: 9px !important;
          row-gap: 6px !important;
          padding: 8px 10px !important;
          border-radius: 13px !important;
        }
        .pcw-col-right .pcw-inspector-head { grid-area: ihead; }
        .pcw-col-right .pcw-packet-json {
          grid-area: ijson;
          min-height: 240px !important;
          max-height: 240px !important;
          overflow: hidden !important;
          padding: 7px 8px !important;
          font-size: 9.5px !important;
          line-height: 1.45 !important;
          border-radius: 10px !important;
        }
        .pcw-col-right .pcw-packet-list {
          grid-area: ilist;
          min-height: 240px !important;
          max-height: 240px !important;
          overflow: hidden !important;
          gap: 4px !important;
        }
        .pcw-col-right .pcw-packet-item {
          padding: 4px 6px !important;
          font-size: 8.5px !important;
          gap: 3px 5px !important;
          grid-template-columns: 20px minmax(0, 1fr) auto !important;
          border-radius: 7px !important;
        }
        .pcw-col-right .pcw-packet-time { display: none !important; }
        .pcw-col-right .pcw-packet-payload { font-size: 8.5px !important; }
      \`;
      document.head.appendChild(style);
    }

    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));

    // Activate Demo Loopback Mode so every control streams wire envelopes.
    if (typeof controller?.pairDemo === 'function') {
      controller.pairDemo();
    } else {
      root.querySelector('[data-pcw-action="pair-demo"]')?.click();
    }
    if (typeof controller?.resize === 'function') controller.resize();
    if (typeof controller?.render === 'function') controller.render();
  `,
  stepScript: `(t, frame, total) => {
    const controller = window.__studioController;
    const stage = document.getElementById('studio-stage');
    if (!controller || !stage) return;
    const canvas = controller.canvas || stage.querySelector('[data-pcw-canvas]');
    const q = (sel) => stage.querySelector(sel);

    const st = window.__clip38State || (window.__clip38State = {
      down: false,
      lastU: 0.2,
      lastV: 0.68,
      dimming: 2,
      volume: 70,
      beamed: false,
      refreshTapped: false,
      modeIdx: -1,
    });

    if (!controller.getState?.().paired) controller.pairDemo?.();

    // ── 1. Capacitive touchpad glide (0.00 → 0.44) ────────────────────────
    if (canvas) {
      const rect = canvas.getBoundingClientRect();
      const sendPointer = (type, u, v, buttons) => {
        canvas.dispatchEvent(new PointerEvent(type, {
          pointerId: 7,
          pointerType: 'touch',
          isPrimary: true,
          clientX: rect.left + u * rect.width,
          clientY: rect.top + v * rect.height,
          bubbles: true,
          cancelable: true,
          buttons,
          button: type === 'pointerup' ? -1 : 0,
          pressure: type === 'pointerup' ? 0 : 1,
        }));
      };

      const glideEnd = 0.44;
      if (t <= glideEnd) {
        const p = Math.min(1, Math.max(0, t / glideEnd));
        const eased = 1 - Math.pow(1 - p, 2.3);
        const u = 0.18 + 0.64 * eased + 0.045 * Math.sin(eased * Math.PI * 3.5);
        const v = 0.72 - 0.40 * eased + 0.14 * Math.sin(eased * Math.PI * 2);
        if (!st.down) {
          sendPointer('pointerdown', u, v, 1);
          st.down = true;
        } else if (Math.hypot(u - st.lastU, v - st.lastV) > 0.002) {
          sendPointer('pointermove', u, v, 1);
        }
        st.lastU = u;
        st.lastV = v;
      } else if (st.down) {
        sendPointer('pointerup', st.lastU, st.lastV, 0);
        st.down = false;
        controller.stopInertia?.();
      }
    }

    // ── 2. Electrochromic dimmer + Bose volume sweep (0.08 → 0.40) ───────
    const ctrlP = Math.min(1, Math.max(0, (t - 0.08) / 0.30));
    const targetDim = 2 + Math.round(3 * ctrlP);
    if (targetDim !== st.dimming) {
      const el = q('[data-pcw-input="dimming"]');
      if (el) {
        el.value = String(targetDim);
        el.dispatchEvent(new Event('input', { bubbles: true }));
      }
      st.dimming = targetDim;
    }
    const targetVol = Math.min(92, Math.round((70 + 22 * ctrlP) / 4) * 4);
    if (targetVol !== st.volume) {
      const el = q('[data-pcw-input="volume"]');
      if (el) {
        el.value = String(targetVol);
        el.dispatchEvent(new Event('input', { bubbles: true }));
      }
      st.volume = targetVol;
    }

    // ── 3. Beam a URL over the wire (0.48) ────────────────────────────────
    if (!st.beamed && t >= 0.47) {
      const input = q('[data-pcw-input="beam-url"]');
      const btn = q('[data-pcw-action="beam-url"]');
      if (input && btn) {
        input.value = 'https://aura.local/studio';
        input.dispatchEvent(new Event('input', { bubbles: true }));
        btn.click();
      }
      st.beamed = true;
    }

    // ── 4. Spatial mode pills + refresh pill (0.54 → 0.94) ────────────────
    const modeTimes = [
      [0.54, 'imax_cinema'],
      [0.64, 'hyper_gaming'],
      [0.74, 'focus_pod'],
      [0.83, 'spatial_party'],
      [0.91, 'command_center'],
    ];
    while (st.modeIdx + 1 < modeTimes.length && t >= modeTimes[st.modeIdx + 1][0]) {
      st.modeIdx += 1;
      const id = modeTimes[st.modeIdx][1];
      q('[data-pcw-action="set-mode"][data-pcw-mode="' + id + '"]')?.click();
    }
    if (!st.refreshTapped && t >= 0.69) {
      q('[data-pcw-action="set-refresh"][data-pcw-refresh="120"]')?.click();
      st.refreshTapped = true;
    }

    controller.render?.();
  }`,
};
