// Video capture spec 31 — Spatial 120x36 SSH Terminal, Git Diff & Teleprompter.
// Mounts the interactive Spatial Dev Cockpit lab, runs shell commands in the
// additive #000000 SSH terminal, then switches through the Side-by-Side Diff
// reviewer and the 18° eye-line Invisible Teleprompter tabs.

export default {
  id: '31-dev-cockpit-ssh-diff',
  title: 'Spatial 120x36 SSH Terminal, Git Diff & Teleprompter',
  category: 'Developer',
  summary: 'Additive #000000 TrueColor VT100 terminal, side-by-side Git diff reviewer, and eye-line prompter.',
  path: '/__studio.html?title=Spatial+Dev+Cockpit',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 21,
  mountLab: {
    modulePath: './js/dev-cockpit-demo.js',
    exportName: 'mountDevCockpitDemo',
    options: {},
  },
  setupScript: `
    // Fit the full dev cockpit cleanly inside the 1280x720 capture viewport.
    const styleId = 'clip-fit-31-dev-cockpit-ssh-diff';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage {
          width: 1240px !important;
          margin: 34px auto 0 !important;
          padding: 0 !important;
        }
        .dc-panels { min-height: 505px !important; }
        .dc-demo {
          border-radius: 20px !important;
        }
        .dc-demo *,
        .dc-demo *::before,
        .dc-demo *::after {
          transition: none !important;
        }
        .dc-head { padding: 13px 20px 11px !important; }
        .dc-mark { width: 36px !important; height: 36px !important; border-radius: 12px !important; }
        .dc-title { font-size: 19px !important; }
        .dc-tab { padding: 7px 11px !important; font-size: 12.5px !important; }
        .dc-panel { padding: 14px 20px 2px !important; }
        .dc-term-screen {
          min-height: 300px !important;
          max-height: 300px !important;
          padding: 12px 16px 8px !important;
          font-size: 12px !important;
          line-height: 1.55 !important;
        }
        .dc-term-bar { padding: 9px 14px !important; }
        .dc-term-form { padding: 9px 14px !important; }
        .dc-chips { padding: 9px 14px 11px !important; }
        .dc-panel-note { margin: 9px 2px 6px !important; font-size: 11px !important; }
        .dc-diff-head { padding: 11px 16px 10px !important; }
        .dc-diff-body { max-height: 286px !important; }
        .dc-diff-foot { padding: 9px 14px 10px !important; }
        .dc-prompter { gap: 18px !important; }
        .dc-prompter-title { font-size: 19px !important; }
        .dc-prompter-blurb { font-size: 12.5px !important; line-height: 1.5 !important; margin-bottom: 10px !important; }
        .dc-eye-card { padding: 8px 11px !important; margin-bottom: 10px !important; }
        .dc-prompter-controls { margin-bottom: 10px !important; }
        .dc-wpm { padding: 9px 12px !important; gap: 5px !important; }
        .dc-prompter-stage { padding: 11px 12px 10px !important; gap: 8px !important; }
        .dc-column { min-height: 230px !important; max-height: 230px !important; padding: 13px 11px !important; }
        .dc-foot { padding: 9px 20px 10px !important; }
      \`;
      document.head.appendChild(style);
    }
    window.scrollTo(0, 0);
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript: `(t, frame, total) => {
    const c = window.__studioController;
    const host = document.getElementById('studio-stage');
    if (!c || !host) return;

    // Terminal beat: run real simulated shell commands on pure-black additive optics.
    if (frame === 0) c.setTab('terminal');
    if (frame === 1) c.runCommand('blood --version');
    if (frame === 5) c.runCommand('doctor');
    if (frame === 6) c.setTab('terminal');

    // Frame 18 — switch to the Git Diff Reviewer and drop inline review notes.
    if (frame === 18) c.setTab('diff');
    if (frame === 19) {
      const addRow = host.querySelector('.dc-panel-diff [data-dc-row-type="add"]');
      if (addRow) addRow.click();
    }
    if (frame === 23) {
      const delRow = host.querySelector('.dc-panel-diff [data-dc-row-type="del"]');
      if (delRow) delRow.click();
    }
    if (frame === 26) {
      const next = host.querySelector('.dc-panel-diff [data-dc-action="diff-next"]');
      if (next) next.click();
    }

    // Frame 30 — switch to the 18° eye-line Invisible Teleprompter and voice-sync.
    if (frame === 30) {
      c.setTab('prompter');
      c.setWpm(165);
      c.togglePlayback();
    }
    if (frame >= 31) {
      c.syncVoice();
      if (frame % 2 === 0) c.syncVoice();
    }
  }`,
};
